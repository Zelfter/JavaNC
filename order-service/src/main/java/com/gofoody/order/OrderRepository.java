package com.gofoody.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.gofoody.common.Events;
import com.gofoody.common.Headers;
import com.gofoody.common.ResilientHttpClient;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.sql.DataSource;
import java.net.http.HttpResponse;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

@Startup
@ApplicationScoped
public class OrderRepository {
    private static final Logger LOG = Logger.getLogger(OrderRepository.class.getName());
    private static final Set<String> VALID_STATUSES = Set.of(
            "PLACED", "PREPARING", "OUT_FOR_DELIVERY", "DELIVERED", "CANCELLED");

    @Inject
    DataSource ds;

    @ConfigProperty(name = "order.catalog.url", defaultValue = "http://localhost:8082")
    String catalogUrl;

    @ConfigProperty(name = "order.review.url", defaultValue = "http://localhost:8084")
    String reviewUrl;

    private final ResilientHttpClient http = new ResilientHttpClient();
    private final ScheduledExecutorService outboxScheduler = Executors.newSingleThreadScheduledExecutor();

    @PostConstruct
    void init() {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS cart_items (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    user_id BIGINT NOT NULL,
                    menu_item_id BIGINT NOT NULL,
                    restaurant_id BIGINT NOT NULL DEFAULT 0,
                    item_name VARCHAR(150) NOT NULL,
                    restaurant_name VARCHAR(150),
                    price DOUBLE NOT NULL,
                    image VARCHAR(255),
                    quantity INT NOT NULL DEFAULT 1
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS orders (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    user_id BIGINT NOT NULL,
                    customer_name VARCHAR(150),
                    restaurant_name VARCHAR(150),
                    items TEXT,
                    total DOUBLE NOT NULL,
                    payment_method VARCHAR(40),
                    delivery_address VARCHAR(255),
                    status VARCHAR(50) DEFAULT 'PLACED',
                    idempotency_key VARCHAR(100) UNIQUE,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS order_items (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    order_id BIGINT NOT NULL,
                    menu_item_id BIGINT NOT NULL,
                    item_name VARCHAR(150) NOT NULL,
                    restaurant_name VARCHAR(150),
                    unit_price DOUBLE NOT NULL,
                    quantity INT NOT NULL,
                    line_total DOUBLE NOT NULL
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS outbox_events (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    event_id VARCHAR(64) UNIQUE NOT NULL,
                    event_type VARCHAR(64) NOT NULL,
                    payload TEXT NOT NULL,
                    published BOOLEAN DEFAULT FALSE,
                    attempts INT DEFAULT 0,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize order_db: " + e.getMessage(), e);
        }

        outboxScheduler.scheduleWithFixedDelay(this::dispatchPendingOutbox, 5, 10, TimeUnit.SECONDS);
    }

    @PreDestroy
    void shutdown() {
        outboxScheduler.shutdownNow();
    }

    public static class CatalogMenuSnapshot {
        public long id;
        public long restaurantId;
        public String restaurantName;
        public String name;
        public double price;
        public String image;
        public boolean active;
    }

    public CatalogMenuSnapshot fetchCatalogItem(long menuItemId, String correlationId) {
        String url = catalogUrl.replaceAll("/$", "") + "/api/menu/" + menuItemId;
        Map<String, String> headers = correlationId == null ? Map.of() : Map.of(Headers.CORRELATION_ID, correlationId);
        HttpResponse<String> res = http.get("catalog-service", url, headers);
        if (res.statusCode() == 404) return null;
        if (res.statusCode() != 200) {
            throw new RuntimeException("catalog-service returned HTTP " + res.statusCode());
        }
        try {
            JsonNode n = ResilientHttpClient.MAPPER.readTree(res.body());
            CatalogMenuSnapshot snap = new CatalogMenuSnapshot();
            snap.id = n.path("id").asLong();
            snap.restaurantId = n.path("restaurantId").asLong();
            snap.restaurantName = n.path("restaurantName").asText("");
            snap.name = n.path("name").asText("");
            snap.price = n.path("price").asDouble();
            snap.image = n.path("image").asText("/static/noimage.png");
            snap.active = n.path("active").asBoolean(true);
            return snap;
        } catch (Exception e) {
            throw new RuntimeException("Invalid response from catalog-service", e);
        }
    }

    public void addToCart(long userId, CatalogMenuSnapshot item, int qty) {
        int addQty = Math.max(1, qty);
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement find = c.prepareStatement(
                    "SELECT id FROM cart_items WHERE user_id=? AND menu_item_id=?")) {
                find.setLong(1, userId);
                find.setLong(2, item.id);
                try (ResultSet rs = find.executeQuery()) {
                    if (rs.next()) {
                        long cid = rs.getLong("id");
                        try (PreparedStatement up = c.prepareStatement(
                                "UPDATE cart_items SET quantity=quantity+?, price=?, item_name=?, restaurant_name=?, image=? WHERE id=?")) {
                            up.setInt(1, addQty);
                            up.setDouble(2, item.price);
                            up.setString(3, item.name);
                            up.setString(4, item.restaurantName);
                            up.setString(5, item.image);
                            up.setLong(6, cid);
                            up.executeUpdate();
                        }
                        return;
                    }
                }
            }
            try (PreparedStatement ins = c.prepareStatement(
                    "INSERT INTO cart_items(user_id,menu_item_id,restaurant_id,item_name,restaurant_name,price,image,quantity) VALUES(?,?,?,?,?,?,?,?)")) {
                ins.setLong(1, userId);
                ins.setLong(2, item.id);
                ins.setLong(3, item.restaurantId);
                ins.setString(4, item.name);
                ins.setString(5, item.restaurantName);
                ins.setDouble(6, item.price);
                ins.setString(7, item.image);
                ins.setInt(8, addQty);
                ins.executeUpdate();
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<CartItem> cart(long userId) {
        List<CartItem> list = new ArrayList<>();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM cart_items WHERE user_id=? ORDER BY id DESC")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    CartItem x = new CartItem();
                    x.id = rs.getLong("id");
                    x.userId = rs.getLong("user_id");
                    x.menuItemId = rs.getLong("menu_item_id");
                    x.restaurantId = rs.getLong("restaurant_id");
                    x.itemName = rs.getString("item_name");
                    x.restaurantName = rs.getString("restaurant_name");
                    x.price = rs.getDouble("price");
                    x.quantity = rs.getInt("quantity");
                    x.image = rs.getString("image");
                    list.add(x);
                }
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void removeCart(long cartId, long userId) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM cart_items WHERE id=? AND user_id=?")) {
            ps.setLong(1, cartId);
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void clearCart(long userId) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM cart_items WHERE user_id=?")) {
            ps.setLong(1, userId);
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public OrderRow findByIdempotencyKey(String key) {
        if (key == null || key.isBlank()) return null;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM orders WHERE idempotency_key=?")) {
            ps.setString(1, key.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapOrder(rs) : null;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public OrderRow placeOrder(long userId, String customerName, String address, String payment,
                               String idempotencyKey, String correlationId) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            OrderRow existing = findByIdempotencyKey(idempotencyKey);
            if (existing != null) return existing;
        }

        List<CartItem> items = cart(userId);
        if (items.isEmpty()) {
            throw new IllegalStateException("Giỏ hàng trống");
        }

        // Verify live price & availability against catalog-service (no cross-DB JOIN)
        double total = 0;
        List<String> summaryParts = new ArrayList<>();
        for (CartItem ci : items) {
            CatalogMenuSnapshot snap = fetchCatalogItem(ci.menuItemId, correlationId);
            if (snap == null || !snap.active) {
                throw new IllegalStateException("Món '" + ci.itemName + "' không còn khả dụng");
            }
            ci.itemName = snap.name;
            ci.price = snap.price;
            ci.restaurantName = snap.restaurantName;
            total += snap.price * ci.quantity;
            summaryParts.add(snap.name + " x" + ci.quantity);
        }

        String namesSummary = String.join(", ", summaryParts);
        String restaurant = items.get(0).restaurantName;
        String idemKey = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();

        long orderId;
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO orders(user_id,customer_name,restaurant_name,items,total,payment_method,delivery_address,status,idempotency_key) VALUES(?,?,?,?,?,?,?,?,?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setLong(1, userId);
                    ps.setString(2, customerName == null ? ("User #" + userId) : customerName);
                    ps.setString(3, restaurant);
                    ps.setString(4, namesSummary);
                    ps.setDouble(5, total);
                    ps.setString(6, payment);
                    ps.setString(7, address);
                    ps.setString(8, "PLACED");
                    if (idemKey == null) ps.setNull(9, Types.VARCHAR); else ps.setString(9, idemKey);
                    ps.executeUpdate();
                    try (ResultSet k = ps.getGeneratedKeys()) {
                        if (!k.next()) throw new SQLException("Failed to get generated order id");
                        orderId = k.getLong(1);
                    }
                }

                // Snapshot line items inside the same local transaction
                try (PreparedStatement itemPs = c.prepareStatement(
                        "INSERT INTO order_items(order_id,menu_item_id,item_name,restaurant_name,unit_price,quantity,line_total) VALUES(?,?,?,?,?,?,?)")) {
                    for (CartItem ci : items) {
                        itemPs.setLong(1, orderId);
                        itemPs.setLong(2, ci.menuItemId);
                        itemPs.setString(3, ci.itemName);
                        itemPs.setString(4, ci.restaurantName);
                        itemPs.setDouble(5, ci.price);
                        itemPs.setInt(6, ci.quantity);
                        itemPs.setDouble(7, ci.price * ci.quantity);
                        itemPs.addBatch();
                    }
                    itemPs.executeBatch();
                }

                // Clear cart inside the same local transaction
                try (PreparedStatement clr = c.prepareStatement("DELETE FROM cart_items WHERE user_id=?")) {
                    clr.setLong(1, userId);
                    clr.executeUpdate();
                }

                // Record OrderPlaced integration event in Transactional Outbox
                Events.OrderPlacedEvent ev = new Events.OrderPlacedEvent();
                ev.eventId = UUID.randomUUID().toString();
                ev.orderId = orderId;
                ev.userId = userId;
                ev.customerName = customerName;
                ev.restaurantName = restaurant;
                ev.items = namesSummary;
                ev.total = total;
                ev.paymentMethod = payment;
                ev.occurredAt = Instant.now().toString();

                try (PreparedStatement ob = c.prepareStatement(
                        "INSERT INTO outbox_events(event_id,event_type,payload) VALUES(?,?,?)")) {
                    ob.setString(1, ev.eventId);
                    ob.setString(2, "OrderPlaced");
                    ob.setString(3, ResilientHttpClient.MAPPER.writeValueAsString(ev));
                    ob.executeUpdate();
                }

                c.commit();
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        } catch (Exception e) {
            throw new RuntimeException("Không thể tạo đơn hàng: " + e.getMessage(), e);
        }

        outboxScheduler.execute(this::dispatchPendingOutbox);
        return findOrder(orderId);
    }

    public OrderRow findOrder(long id) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM orders WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapOrder(rs) : null;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<OrderRow> orders(long userId, String role) {
        List<OrderRow> list = new ArrayList<>();
        boolean customerOnly = "CUSTOMER".equalsIgnoreCase(role);
        String sql = "SELECT * FROM orders" + (customerOnly ? " WHERE user_id=?" : "") + " ORDER BY id DESC";
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            if (customerOnly) ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapOrder(rs));
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public boolean updateOrderStatus(long orderId, String status) {
        String st = status == null ? "" : status.trim().toUpperCase();
        if (!VALID_STATUSES.contains(st)) {
            throw new IllegalArgumentException("Trạng thái không hợp lệ: " + status);
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE orders SET status=? WHERE id=?")) {
            ps.setString(1, st);
            ps.setLong(2, orderId);
            return ps.executeUpdate() > 0;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public int countOrders() {
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM orders")) {
            rs.next();
            return rs.getInt(1);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public double revenue() {
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COALESCE(SUM(total),0) FROM orders WHERE status <> 'CANCELLED'")) {
            rs.next();
            return rs.getDouble(1);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    void dispatchPendingOutbox() {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, payload FROM outbox_events WHERE published=FALSE AND attempts < 10 ORDER BY id LIMIT 20");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long rowId = rs.getLong("id");
                String payload = rs.getString("payload");
                try {
                    String target = reviewUrl.replaceAll("/$", "") + "/internal/events/order-placed";
                    HttpResponse<String> res = http.postJson(
                            "review-service", target, payload,
                            Map.of(Headers.INTERNAL_TOKEN, Headers.internalToken()), false);
                    if (res.statusCode() >= 200 && res.statusCode() < 300) {
                        try (PreparedStatement up = c.prepareStatement(
                                "UPDATE outbox_events SET published=TRUE, attempts=attempts+1 WHERE id=?")) {
                            up.setLong(1, rowId);
                            up.executeUpdate();
                        }
                    } else {
                        incAttempt(c, rowId);
                    }
                } catch (Exception ex) {
                    incAttempt(c, rowId);
                    LOG.fine("Outbox OrderPlaced deferred: " + ex.getMessage());
                }
            }
        } catch (Exception e) {
            LOG.fine("Outbox scan skipped: " + e.getMessage());
        }
    }

    private void incAttempt(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE outbox_events SET attempts=attempts+1 WHERE id=?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    private OrderRow mapOrder(ResultSet rs) throws SQLException {
        OrderRow o = new OrderRow();
        o.id = rs.getLong("id");
        o.userId = rs.getLong("user_id");
        o.customerName = rs.getString("customer_name");
        o.restaurantName = rs.getString("restaurant_name");
        o.items = rs.getString("items");
        o.total = rs.getDouble("total");
        o.paymentMethod = rs.getString("payment_method");
        o.deliveryAddress = rs.getString("delivery_address");
        o.status = rs.getString("status");
        o.createdAt = String.valueOf(rs.getTimestamp("created_at"));
        return o;
    }
}

