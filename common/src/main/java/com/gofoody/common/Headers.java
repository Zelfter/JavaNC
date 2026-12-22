package com.gofoody.common;

/**
 * Standard HTTP header names used across Go Foody microservices.
 */
public final class Headers {
    private Headers() {}

    public static final String CORRELATION_ID = "X-Correlation-Id";
    public static final String USER_ID = "X-User-Id";
    public static final String USER_NAME = "X-User-Name";
    public static final String USER_ROLE = "X-User-Role";
    public static final String INTERNAL_TOKEN = "X-Internal-Token";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String AUTHORIZATION = "Authorization";
    public static final String AUTH_COOKIE = "gf_token";

    public static final String DEFAULT_JWT_SECRET = "gofoody-dev-jwt-secret-change-in-production-2026!";
    public static final String DEFAULT_INTERNAL_TOKEN = "gofoody-internal-service-token-dev";

    public static String jwtSecret() {
        String env = System.getenv("JWT_SECRET");
        return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_JWT_SECRET;
    }

    public static String internalToken() {
        String env = System.getenv("INTERNAL_SERVICE_TOKEN");
        return (env != null && !env.isBlank()) ? env.trim() : DEFAULT_INTERNAL_TOKEN;
    }
}

