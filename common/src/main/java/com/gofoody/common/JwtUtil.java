package com.gofoody.common;

import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lightweight HS256 JWT signer & verifier using pure JDK cryptography.
 * Zero extra dependencies required.
 */
public final class JwtUtil {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();
    private static final String HEADER_B64 = B64_ENC.encodeToString(
            "{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private JwtUtil() {}

    public static final class Claims {
        public long userId;
        public String username;
        public String role;
        public String fullName;
        public long exp;

        public boolean hasRole(String... allowed) {
            if (role == null) return false;
            for (String a : allowed) {
                if (a.equalsIgnoreCase(role)) return true;
            }
            return false;
        }
    }

    public static String sign(long userId, String username, String role, String fullName,
                              String secret, long ttlSeconds) {
        try {
            long now = Instant.now().getEpochSecond();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sub", String.valueOf(userId));
            payload.put("username", username);
            payload.put("role", role);
            payload.put("name", fullName == null ? username : fullName);
            payload.put("iat", now);
            payload.put("exp", now + ttlSeconds);

            String payloadB64 = B64_ENC.encodeToString(MAPPER.writeValueAsBytes(payload));
            String signingInput = HEADER_B64 + "." + payloadB64;
            String sigB64 = B64_ENC.encodeToString(hmacSha256(signingInput, secret));
            return signingInput + "." + sigB64;
        } catch (Exception e) {
            throw new RuntimeException("Failed to sign JWT", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static Claims verify(String token, String secret) {
        if (token == null || token.isBlank()) return null;
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) return null;

            String signingInput = parts[0] + "." + parts[1];
            byte[] expected = hmacSha256(signingInput, secret);
            byte[] actual = B64_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) return null;

            byte[] payloadBytes = B64_DEC.decode(parts[1]);
            Map<String, Object> payload = MAPPER.readValue(payloadBytes, Map.class);

            long exp = ((Number) payload.getOrDefault("exp", 0)).longValue();
            if (Instant.now().getEpochSecond() >= exp) return null;

            Claims c = new Claims();
            c.userId = Long.parseLong(String.valueOf(payload.get("sub")));
            c.username = String.valueOf(payload.get("username"));
            c.role = String.valueOf(payload.get("role"));
            c.fullName = String.valueOf(payload.getOrDefault("name", c.username));
            c.exp = exp;
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    public static String extractBearer(String authorizationHeader) {
        if (authorizationHeader == null) return null;
        if (authorizationHeader.startsWith("Bearer ") || authorizationHeader.startsWith("bearer ")) {
            return authorizationHeader.substring(7).trim();
        }
        return null;
    }

    private static byte[] hmacSha256(String data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }
}

