package com.gofoody.catalog;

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
public class CatalogRepository {
    private static final Logger LOG = Logger.getLogger(CatalogRepository.class.getName());

    @Inject
    DataSource ds;

    @ConfigProperty(name = "catalog.chatbot.url", defaultValue = "http://localhost:8085")
    String chatbotUrl;

    private final ResilientHttpClient http = new ResilientHttpClient();
    private final ScheduledExecutorService outboxScheduler = Executors.newSingleThreadScheduledExecutor();

    @PostConstruct
    void init() {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS restaurants (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    name VARCHAR(150) NOT NULL,
                    place VARCHAR(50) NOT NULL,
                    address VARCHAR(255),
                    image VARCHAR(255),
                    rating DOUBLE DEFAULT 4.5,
                    manager_id BIGINT,
                    active BOOLEAN DEFAULT TRUE
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS menu_items (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    restaurant_id BIGINT NOT NULL,
                    name VARCHAR(150) NOT NULL,
                    description VARCHAR(255),
                    price DOUBLE NOT NULL,
                    image VARCHAR(255),
                    active BOOLEAN DEFAULT TRUE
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
            seed(c);
            migrateLegacyImagePaths(c);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize catalog_db: " + e.getMessage(), e);
        }

        // Background outbox relay (Transactional Outbox Pattern)
        outboxScheduler.scheduleWithFixedDelay(this::dispatchPendingOutbox, 5, 10, TimeUnit.SECONDS);
    }

    @PreDestroy
    void shutdown() {
        outboxScheduler.shutdownNow();
    }

    private void seed(Connection c) throws SQLException {
        if (count(c, "restaurants") == 0) {
            insertRestaurant(c, "KFC", "CALICUT", "Focus Mall, Calicut", "/static/kfc_homepage.png", 4.6, 2);
            insertRestaurant(c, "Pizza Hut", "CALICUT", "Mavoor Road, Calicut", "/static/pizza_homepage.jpg", 4.4, 2);
            insertRestaurant(c, "Cabane Bambou", "KANNUR", "Town Square, Kannur", "/static/chicken.jpg", 4.7, 2);
            insertRestaurant(c, "Baskin Robbins", "TLY", "Thalassery Center", "/static/baskins_homepage.jpg", 4.5, 2);
            insertRestaurant(c, "Coffee House", "TLY", "Beach Road, TLY", "/static/cofee.jpg", 4.3, 2);
            seedMenu(c);
        }
    }

    private void seedMenu(Connection c) throws SQLException {
        Map<String, Long> r = new HashMap<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT id, name FROM restaurants")) {
            while (rs.next()) r.put(rs.getString("name"), rs.getLong("id"));
        }
        insertMenu(c, r.get("KFC"), "Zinger Burger", "Crispy chicken burger", 149, "/static/dish/calicut_kfc_zinger_burger.jpg");
        insertMenu(c, r.get("KFC"), "KFC Chizza", "Chicken pizza special", 199, "/static/dish/calicut_kfc_chizza.jpg");
        insertMenu(c, r.get("KFC"), "4 Pc Hot & Crispy", "Fried chicken combo", 299, "/static/dish/calicut_kfc_4pc_hot_crispy.jpg");
        insertMenu(c, r.get("Pizza Hut"), "Paneer Tikka Pizza", "Cheesy paneer pizza", 229, "/static/paneer-tikka.jpg");
        insertMenu(c, r.get("Pizza Hut"), "Veggie Pizza", "Fresh vegetable pizza", 189, "/static/pizza_homepage.jpg");
        insertMenu(c, r.get("Cabane Bambou"), "Butter Chicken", "Rich creamy chicken curry", 220, "/static/dish/kannur_cabane_bambou_butter_chicken.jpg");
        insertMenu(c, r.get("Cabane Bambou"), "Butter Naan", "Soft Indian bread", 40, "/static/dish/kannur_cabane_bambou_butter_naan.jpg");
        insertMenu(c, r.get("Cabane Bambou"), "Chicken Fried Rice", "Fried rice with chicken", 160, "/static/dish/kannur_cabane_bambou_chicken_fried_rice.jpg");
        insertMenu(c, r.get("Baskin Robbins"), "Chocolate Ice Cream", "Classic scoop", 90, "/static/baskins_homepage.jpg");
        insertMenu(c, r.get("Coffee House"), "Masala Dosa", "South Indian breakfast", 70, "/static/Masala-Dosa.jpg");
        insertMenu(c, r.get("Coffee House"), "Coffee", "Hot coffee", 40, "/static/cofee1.jpg");
    }

    /** Upgrade legacy image paths containing spaces or '&' to URL-safe filenames. */
    private void migrateLegacyImagePaths(Connection c) {
        Map<String, String> renames = Map.of(
                "/static/dish/CALICUT_KFC_zinger burger.jpg", "/static/dish/calicut_kfc_zinger_burger.jpg",
                "/static/dish/CALICUT_KFC_KFC chizza.jpg", "/static/dish/calicut_kfc_chizza.jpg",
                "/static/dish/CALICUT_KFC_4 Pc Hot & Crispy.jpg", "/static/dish/calicut_kfc_4pc_hot_crispy.jpg",
                "/static/dish/KANNUR_Cabane_Bambou_Butter Chicken.jpg", "/static/dish/kannur_cabane_bambou_butter_chicken.jpg",
                "/static/dish/KANNUR_Cabane_Bambou_Butter naan.jpg", "/static/dish/kannur_cabane_bambou_butter_naan.jpg",
                "/static/dish/KANNUR_Cabane_Bambou_Chicken fried rice.jpg", "/static/dish/kannur_cabane_bambou_chicken_fried_rice.jpg"
        );
        try (PreparedStatement ps = c.prepareStatement("UPDATE menu_items SET image=? WHERE image=?")) {
            for (Map.Entry<String, String> e : renames.entrySet()) {
                ps.setString(1, e.getValue());
                ps.setString(2, e.getKey());
                ps.executeUpdate();
            }
        } catch (Exception ex) {
            LOG.fine("Legacy image path migration skipped: " + ex.getMessage());
        }
    }

    public List<Restaurant> restaurants(String place, String q) {
        List<Restaurant> list = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM restaurants WHERE active=TRUE");
        List<Object> params = new ArrayList<>();
        if (place != null && !place.isBlank()) {
            sql.append(" AND place=?");
            params.add(place.trim().toUpperCase());
        }
        if (q != null && !q.isBlank()) {
            sql.append(" AND (name LIKE ? OR address LIKE ?)");
            params.add("%" + q.trim() + "%");
            params.add("%" + q.trim() + "%");
        }
        sql.append(" ORDER BY place, name");
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql.toString())) {
            bind(ps, params.toArray());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapRestaurant(rs));
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public Restaurant restaurant(long id) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM restaurants WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapRestaurant(rs) : null;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public Restaurant addRestaurant(String name, String place, String address, String image, long managerId) {
        String img = (image == null || image.isBlank()) ? "/static/food.jpg" : image.trim();
        try (Connection c = ds.getConnection()) {
            long id = insertRestaurant(c, name.trim(), place.trim().toUpperCase(), address, img, 4.5, managerId);
            return restaurant(id);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<MenuItem> menu(long restaurantId, String q, String place, Double minPrice, Double maxPrice) {
        List<MenuItem> list = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT m.*, r.name restaurant_name, r.place restaurant_place " +
                "FROM menu_items m JOIN restaurants r ON m.restaurant_id=r.id WHERE m.active=TRUE");
        List<Object> params = new ArrayList<>();
        if (restaurantId > 0) {
            sql.append(" AND m.restaurant_id=?");
            params.add(restaurantId);
        }
        if (place != null && !place.isBlank()) {
            sql.append(" AND r.place=?");
            params.add(place.trim().toUpperCase());
        }
        if (minPrice != null) {
            sql.append(" AND m.price>=?");
            params.add(minPrice);
        }
        if (maxPrice != null) {
            sql.append(" AND m.price<=?");
            params.add(maxPrice);
        }
        if (q != null && !q.isBlank()) {
            sql.append(" AND (m.name LIKE ? OR m.description LIKE ?)");
            params.add("%" + q.trim() + "%");
            params.add("%" + q.trim() + "%");
        }
        sql.append(" ORDER BY m.id DESC");
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql.toString())) {
            bind(ps, params.toArray());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(mapMenu(rs));
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public MenuItem menuItem(long id) {
        String sql = "SELECT m.*, r.name restaurant_name, r.place restaurant_place " +
                "FROM menu_items m JOIN restaurants r ON m.restaurant_id=r.id WHERE m.id=?";
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapMenu(rs) : null;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public MenuItem addMenu(long restaurantId, String name, String desc, double price, String image) {
        String img = (image == null || image.isBlank()) ? "/static/noimage.png" : image.trim();
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            long id;
            try {
                id = insertMenu(c, restaurantId, name.trim(), desc, price, img);
                recordMenuChangedOutbox(c, "CREATED", id, restaurantId, name.trim(), price);
                c.commit();
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
            triggerOutboxAsync();
            return menuItem(id);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public boolean updatePrice(long id, double price) {
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                MenuItem existing = menuItem(id);
                if (existing == null) return false;
                try (PreparedStatement ps = c.prepareStatement("UPDATE menu_items SET price=? WHERE id=?")) {
                    ps.setDouble(1, price);
                    ps.setLong(2, id);
                    ps.executeUpdate();
                }
                recordMenuChangedOutbox(c, "UPDATED_PRICE", id, existing.restaurantId, existing.name, price);
                c.commit();
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
            triggerOutboxAsync();
            return true;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public boolean deleteMenu(long id) {
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                MenuItem existing = menuItem(id);
                if (existing == null) return false;
                try (PreparedStatement ps = c.prepareStatement("UPDATE menu_items SET active=FALSE WHERE id=?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
                recordMenuChangedOutbox(c, "DELETED", id, existing.restaurantId, existing.name, existing.price);
                c.commit();
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
            triggerOutboxAsync();
            return true;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public int countTable(String table) {
        if (!"restaurants".equals(table) && !"menu_items".equals(table)) {
            throw new IllegalArgumentException("Invalid table");
        }
        try (Connection c = ds.getConnection()) {
            return (int) count(c, table);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void recordMenuChangedOutbox(Connection c, String action, long menuItemId,
                                         long restaurantId, String name, double price) throws Exception {
        Events.MenuItemChangedEvent ev = new Events.MenuItemChangedEvent();
        ev.eventId = UUID.randomUUID().toString();
        ev.action = action;
        ev.menuItemId = menuItemId;
        ev.restaurantId = restaurantId;
        ev.name = name;
        ev.price = price;
        ev.occurredAt = Instant.now().toString();

        String payload = ResilientHttpClient.MAPPER.writeValueAsString(ev);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO outbox_events(event_id, event_type, payload) VALUES(?,?,?)")) {
            ps.setString(1, ev.eventId);
            ps.setString(2, "MenuItemChanged");
            ps.setString(3, payload);
            ps.executeUpdate();
        }
    }

    private void triggerOutboxAsync() {
        outboxScheduler.execute(this::dispatchPendingOutbox);
    }

    void dispatchPendingOutbox() {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, event_id, payload FROM outbox_events WHERE published=FALSE AND attempts < 10 ORDER BY id LIMIT 20");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long rowId = rs.getLong("id");
                String payload = rs.getString("payload");
                try {
                    String target = chatbotUrl.replaceAll("/$", "") + "/internal/events/menu-changed";
                    HttpResponse<String> res = http.postJson(
                            "chatbot-service", target, payload,
                            Map.of(Headers.INTERNAL_TOKEN, Headers.internalToken()), false);
                    if (res.statusCode() >= 200 && res.statusCode() < 300) {
                        markPublished(c, rowId);
                    } else {
                        incAttempt(c, rowId);
                    }
                } catch (Exception ex) {
                    incAttempt(c, rowId);
                    LOG.fine("Outbox MenuItemChanged deferred: " + ex.getMessage());
                }
            }
        } catch (Exception e) {
            LOG.fine("Outbox scan skipped: " + e.getMessage());
        }
    }

    private void markPublished(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE outbox_events SET published=TRUE, attempts=attempts+1 WHERE id=?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    private void incAttempt(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE outbox_events SET attempts=attempts+1 WHERE id=?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    private long count(Connection c, String table) throws SQLException {
        String where = "menu_items".equals(table) ? " WHERE active=TRUE" : "";
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table + where)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long insertRestaurant(Connection c, String name, String place, String address,
                                  String image, double rating, long managerId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO restaurants(name,place,address,image,rating,manager_id) VALUES(?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, place);
            ps.setString(3, address);
            ps.setString(4, image);
            ps.setDouble(5, rating);
            ps.setLong(6, managerId);
            ps.executeUpdate();
            try (ResultSet k = ps.getGeneratedKeys()) {
                return k.next() ? k.getLong(1) : 0;
            }
        }
    }

    private long insertMenu(Connection c, long rid, String name, String desc,
                            double price, String image) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO menu_items(restaurant_id,name,description,price,image) VALUES(?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, rid);
            ps.setString(2, name);
            ps.setString(3, desc);
            ps.setDouble(4, price);
            ps.setString(5, image);
            ps.executeUpdate();
            try (ResultSet k = ps.getGeneratedKeys()) {
                return k.next() ? k.getLong(1) : 0;
            }
        }
    }

    private void bind(PreparedStatement ps, Object... args) throws SQLException {
        for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
    }

    private Restaurant mapRestaurant(ResultSet rs) throws SQLException {
        Restaurant r = new Restaurant();
        r.id = rs.getLong("id");
        r.name = rs.getString("name");
        r.place = rs.getString("place");
        r.address = rs.getString("address");
        r.image = rs.getString("image");
        r.rating = rs.getDouble("rating");
        r.managerId = rs.getLong("manager_id");
        return r;
    }

    private MenuItem mapMenu(ResultSet rs) throws SQLException {
        MenuItem m = new MenuItem();
        m.id = rs.getLong("id");
        m.restaurantId = rs.getLong("restaurant_id");
        m.name = rs.getString("name");
        m.description = rs.getString("description");
        m.price = rs.getDouble("price");
        m.image = rs.getString("image");
        m.active = rs.getBoolean("active");
        try { m.restaurantName = rs.getString("restaurant_name"); } catch (Exception ignored) {}
        try { m.place = rs.getString("restaurant_place"); } catch (Exception ignored) {}
        return m;
    }
}

