package com.gofoody.webui;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class Html {
    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Formats a numeric price amount as Vietnamese Dong (e.g. "149 VNĐ", "1.500 VNĐ"). */
    public static String vnd(double amount) {
        if (Math.floor(amount) == amount) {
            return String.format(Locale.US, "%,.0f VNĐ", amount).replace(',', '.');
        }
        return String.format(Locale.US, "%,.2f VNĐ", amount).replace(',', '.');
    }

    /** Safely encodes static image paths while preserving literal '&' for Quarkus static resources. */
    public static String imgUrl(String raw) {
        if (raw == null || raw.isBlank()) return "/static/noimage.png";
        String trimmed = raw.trim();
        String[] parts = trimmed.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            if (parts[i].isEmpty()) continue;
            sb.append(URLEncoder.encode(parts[i], StandardCharsets.UTF_8)
                    .replace("+", "%20")
                    .replace("%26", "&"));
        }
        return trimmed.startsWith("/") ? "/" + sb.toString().replaceFirst("^/+", "") : sb.toString();
    }

    public static String layout(String title, String username, String role, String body) {
        String auth = username == null ? """
                <a href='/login'>Login</a>
                <a href='/signup'>Signup</a>
                """ : """
                <span class='hello'>Xin chào, %s (%s)</span>
                <a href='/logout'>Logout</a>
                """.formatted(esc(username), esc(role));
        String admin = "ADMIN".equals(role) ? "<a href='/admin'>Admin</a>" : "";
        String manager = ("MANAGER".equals(role) || "ADMIN".equals(role)) ? "<a href='/manager'>Manager</a>" : "";
        return """
                <!DOCTYPE html>
                <html lang='vi'>
                <head>
                    <meta charset='UTF-8'>
                    <meta name='viewport' content='width=device-width, initial-scale=1.0'>
                    <title>%s</title>
                    <link rel='stylesheet' href='/static/app.css'>
                </head>
                <body>
                    <nav class='topbar'>
                        <a class='brand' href='/'>🍔 Go Foody</a>
                        <div class='links'>
                            <a href='/'>Home</a>
                            <a href='/places/TLY'>TLY</a>
                            <a href='/places/KANNUR'>KANNUR</a>
                            <a href='/places/CALICUT'>CALICUT</a>
                            <a href='/cart'>Cart</a>
                            <a href='/orders'>Orders</a>
                            <a href='/contact'>Contact</a>
                            %s %s %s
                        </div>
                    </nav>
                    <main>%s</main>
                    <footer>Go Foody v2.0 - Microservices Architecture on Java Quarkus</footer>
                </body>
                </html>
                """.formatted(esc(title), admin, manager, auth, body) + ChatbotWidget.widget();
    }

    public static String alert(String message) {
        if (message == null || message.isBlank()) return "";
        return "<div class='alert'>" + esc(message) + "</div>";
    }
}

