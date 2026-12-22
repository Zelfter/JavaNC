package com.gofoody.identity;

import com.gofoody.common.PasswordUtil;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

@Startup
@ApplicationScoped
public class IdentityRepository {
    @Inject
    DataSource ds;

    @PostConstruct
    void init() {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("""
                CREATE TABLE IF NOT EXISTS app_users (
                    id BIGINT PRIMARY KEY AUTO_INCREMENT,
                    username VARCHAR(80) UNIQUE NOT NULL,
                    password VARCHAR(255) NOT NULL,
                    full_name VARCHAR(150),
                    email VARCHAR(150),
                    phone VARCHAR(30),
                    role VARCHAR(20) NOT NULL,
                    active BOOLEAN DEFAULT TRUE,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            seed(c);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize identity_db: " + e.getMessage(), e);
        }
    }

    private void seed(Connection c) throws SQLException {
        if (count(c) == 0) {
            insertUser(c, "admin", PasswordUtil.hash("123"), "Administrator", "admin@gofoody.vn", "0900000000", "ADMIN");
            insertUser(c, "manager", PasswordUtil.hash("123456"), "Restaurant Manager", "manager@gofoody.vn", "0911111111", "MANAGER");
            insertUser(c, "customer", PasswordUtil.hash("123456"), "Customer Demo", "customer@gofoody.vn", "0922222222", "CUSTOMER");
            insertUser(c, "kg28", PasswordUtil.hash("Jammu@123"), "KG 28", "kg28@example.com", "0933333333", "CUSTOMER");
        }
    }

    public User authenticate(String username, String plainPassword) {
        if (username == null || plainPassword == null) return null;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT * FROM app_users WHERE username=? AND active=TRUE")) {
            ps.setString(1, username.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                String stored = rs.getString("password");
                boolean ok;
                if (PasswordUtil.isHashed(stored)) {
                    ok = PasswordUtil.verify(plainPassword, stored);
                } else {
                    // Transparent migration if a legacy plaintext record exists
                    ok = stored != null && stored.equals(plainPassword);
                    if (ok) {
                        upgradePassword(c, rs.getLong("id"), PasswordUtil.hash(plainPassword));
                    }
                }
                return ok ? map(rs) : null;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void upgradePassword(Connection c, long userId, String newHash) {
        try (PreparedStatement ps = c.prepareStatement("UPDATE app_users SET password=? WHERE id=?")) {
            ps.setString(1, newHash);
            ps.setLong(2, userId);
            ps.executeUpdate();
        } catch (Exception ignored) {}
    }

    public boolean usernameExists(String username) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_users WHERE username=?")) {
            ps.setString(1, username.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public User register(String username, String plainPassword, String fullName,
                         String email, String phone, String role) {
        try (Connection c = ds.getConnection()) {
            long id = insertUser(c, username.trim(), PasswordUtil.hash(plainPassword),
                    fullName, email, phone, role == null || role.isBlank() ? "CUSTOMER" : role.toUpperCase());
            return findById(id);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public User findById(long id) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM app_users WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public List<User> findAll() {
        List<User> list = new ArrayList<>();
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT * FROM app_users ORDER BY id DESC")) {
            while (rs.next()) list.add(map(rs));
            return list;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public int countUsers() {
        try (Connection c = ds.getConnection()) {
            return (int) count(c);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private long count(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM app_users")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long insertUser(Connection c, String u, String passwordHash, String name,
                            String email, String phone, String role) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO app_users(username,password,full_name,email,phone,role) VALUES(?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, u);
            ps.setString(2, passwordHash);
            ps.setString(3, name);
            ps.setString(4, email);
            ps.setString(5, phone);
            ps.setString(6, role);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : 0;
            }
        }
    }

    private User map(ResultSet rs) throws SQLException {
        User u = new User();
        u.id = rs.getLong("id");
        u.username = rs.getString("username");
        u.fullName = rs.getString("full_name");
        u.email = rs.getString("email");
        u.phone = rs.getString("phone");
        u.role = rs.getString("role");
        u.active = rs.getBoolean("active");
        u.createdAt = String.valueOf(rs.getTimestamp("created_at"));
        return u;
    }
}

