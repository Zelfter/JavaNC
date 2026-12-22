package com.gofoody.review;

import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

@Startup
@ApplicationScoped
public class ReviewRepository {
    @Inject
    DataSource ds;

    @PostConstruct
    void init() {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS reviews (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    user_id BIGINT,
                    customer_name VARCHAR(150),
                    restaurant_id BIGINT NOT NULL,
                    rating INT NOT NULL,
                    comment VARCHAR(500),
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS messages (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    name VARCHAR(150),
                    email VARCHAR(150),
                    message VARCHAR(800),
                    response VARCHAR(800),
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS notifications (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    title VARCHAR(150),
                    content VARCHAR(800),
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS processed_events (
                    event_id VARCHAR(64) PRIMARY KEY,
                    event_type VARCHAR(64) NOT NULL,
                    processed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize engagement_db: " + e.getMessage(), e);
        }
    }

    public void addReview(long userId, String customerName, long restaurantId, int rating, String comment) {
        int clamped = Math.max(1, Math.min(5, rating));
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO reviews(user_id,customer_name,restaurant_id,rating,comment) VALUES(?,?,?,?,?)")) {
            ps.setLong(1, userId);
            ps.setString(2, customerName == null ? ("User #" + userId) : customerName);
            ps.setLong(3, restaurantId);
            ps.setInt(4, clamped);
            ps.setString(5, comment);
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<ReviewRow> reviews(long restaurantId) {
        List<ReviewRow> list = new ArrayList<>();
        String sql = "SELECT * FROM reviews" + (restaurantId > 0 ? " WHERE restaurant_id=?" : "") + " ORDER BY id DESC";
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            if (restaurantId > 0) ps.setLong(1, restaurantId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ReviewRow r = new ReviewRow();
                    r.id = rs.getLong("id");
                    r.userId = rs.getLong("user_id");
                    r.restaurantId = rs.getLong("restaurant_id");
                    r.customerName = rs.getString("customer_name");
                    r.rating = rs.getInt("rating");
                    r.comment = rs.getString("comment");
                    r.createdAt = String.valueOf(rs.getTimestamp("created_at"));
                    list.add(r);
                }
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public Map<String, Double> ratingSummary() {
        Map<String, Double> out = new LinkedHashMap<>();
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT restaurant_id, AVG(rating) avg_rating FROM reviews GROUP BY restaurant_id")) {
            while (rs.next()) {
                out.put(String.valueOf(rs.getLong("restaurant_id")), rs.getDouble("avg_rating"));
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void addMessage(String name, String email, String message) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO messages(name,email,message) VALUES(?,?,?)")) {
            ps.setString(1, name);
            ps.setString(2, email);
            ps.setString(3, message);
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<MessageRow> messages() {
        List<MessageRow> list = new ArrayList<>();
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT * FROM messages ORDER BY id DESC")) {
            while (rs.next()) {
                MessageRow m = new MessageRow();
                m.id = rs.getLong("id");
                m.name = rs.getString("name");
                m.email = rs.getString("email");
                m.message = rs.getString("message");
                m.response = rs.getString("response");
                m.createdAt = String.valueOf(rs.getTimestamp("created_at"));
                list.add(m);
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public boolean respondMessage(long id, String response) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE messages SET response=? WHERE id=?")) {
            ps.setString(1, response);
            ps.setLong(2, id);
            return ps.executeUpdate() > 0;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<Map<String, Object>> notifications() {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT * FROM notifications ORDER BY id DESC LIMIT 50")) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getLong("id"));
                m.put("title", rs.getString("title"));
                m.put("content", rs.getString("content"));
                m.put("createdAt", String.valueOf(rs.getTimestamp("created_at")));
                list.add(m);
            }
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Idempotent consumer for OrderPlaced integration event. */
    public boolean recordOrderNotificationIdempotent(String eventId, String title, String content) {
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement check = c.prepareStatement(
                        "SELECT 1 FROM processed_events WHERE event_id=?")) {
                    check.setString(1, eventId);
                    try (ResultSet rs = check.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            return false; // Already processed
                        }
                    }
                }
                try (PreparedStatement insEv = c.prepareStatement(
                        "INSERT INTO processed_events(event_id, event_type) VALUES(?,?)")) {
                    insEv.setString(1, eventId);
                    insEv.setString(2, "OrderPlaced");
                    insEv.executeUpdate();
                }
                try (PreparedStatement insNoti = c.prepareStatement(
                        "INSERT INTO notifications(title, content) VALUES(?,?)")) {
                    insNoti.setString(1, title);
                    insNoti.setString(2, content);
                    insNoti.executeUpdate();
                }
                c.commit();
                return true;
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public int countReviews() {
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM reviews")) {
            rs.next();
            return rs.getInt(1);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}

