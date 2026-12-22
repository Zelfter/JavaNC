package com.gofoody.common;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Inter-service HTTP client with Timeout, Bounded Retry, and per-service Circuit Breaker.
 */
public class ResilientHttpClient {
    public static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient http;
    private final Duration requestTimeout;
    private final int maxRetries;
    private final int failureThreshold;
    private final long openCooldownMs;
    private final Map<String, BreakerState> breakers = new ConcurrentHashMap<>();

    private static final class BreakerState {
        final AtomicInteger failures = new AtomicInteger(0);
        final AtomicLong openedAt = new AtomicLong(0);
    }

    public ResilientHttpClient() {
        this(Duration.ofSeconds(2), Duration.ofSeconds(4), 2, 5, 10_000L);
    }

    public ResilientHttpClient(Duration connectTimeout, Duration requestTimeout,
                               int maxRetries, int failureThreshold, long openCooldownMs) {
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.requestTimeout = requestTimeout;
        this.maxRetries = maxRetries;
        this.failureThreshold = failureThreshold;
        this.openCooldownMs = openCooldownMs;
    }

    public HttpResponse<String> get(String serviceKey, String url, Map<String, String> headers) {
        return sendWithResilience(serviceKey, "GET", url, null, headers, true);
    }

    public HttpResponse<String> postJson(String serviceKey, String url, Object body,
                                         Map<String, String> headers, boolean retryable) {
        String json = toJson(body);
        return sendWithResilience(serviceKey, "POST", url, json, headers, retryable);
    }

    public HttpResponse<String> putJson(String serviceKey, String url, Object body,
                                        Map<String, String> headers, boolean retryable) {
        String json = toJson(body);
        return sendWithResilience(serviceKey, "PUT", url, json, headers, retryable);
    }

    public HttpResponse<String> delete(String serviceKey, String url, Map<String, String> headers) {
        return sendWithResilience(serviceKey, "DELETE", url, null, headers, true);
    }

    private HttpResponse<String> sendWithResilience(String serviceKey, String method, String url,
                                                    String jsonBody, Map<String, String> headers,
                                                    boolean retryable) {
        BreakerState state = breakers.computeIfAbsent(serviceKey, k -> new BreakerState());
        long openedAt = state.openedAt.get();
        if (openedAt > 0) {
            if (System.currentTimeMillis() - openedAt < openCooldownMs) {
                throw new RuntimeException("Circuit breaker OPEN for " + serviceKey);
            }
            // Half-open trial
            state.openedAt.set(0);
        }

        int attempts = retryable ? (1 + maxRetries) : 1;
        Exception lastErr = null;
        for (int i = 0; i < attempts; i++) {
            try {
                HttpRequest.Builder rb = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(requestTimeout);
                if (headers != null) {
                    headers.forEach((k, v) -> {
                        if (k != null && v != null && !v.isBlank()) rb.header(k, v);
                    });
                }
                if (jsonBody != null) {
                    rb.header("Content-Type", "application/json; charset=utf-8");
                    rb.method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
                } else {
                    rb.method(method, HttpRequest.BodyPublishers.noBody());
                }
                HttpResponse<String> res = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 500) {
                    recordFailure(state);
                    lastErr = new RuntimeException(serviceKey + " returned HTTP " + res.statusCode());
                    if (retryable && i + 1 < attempts) {
                        sleepQuietly(150L * (i + 1));
                        continue;
                    }
                    return res;
                }
                state.failures.set(0);
                return res;
            } catch (Exception e) {
                recordFailure(state);
                lastErr = e;
                if (retryable && i + 1 < attempts) {
                    sleepQuietly(150L * (i + 1));
                }
            }
        }
        throw new RuntimeException("Call to " + serviceKey + " failed: "
                + (lastErr != null ? lastErr.getMessage() : "unknown"), lastErr);
    }

    private void recordFailure(BreakerState state) {
        if (state.failures.incrementAndGet() >= failureThreshold) {
            state.openedAt.set(System.currentTimeMillis());
        }
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    private static String toJson(Object obj) {
        if (obj == null) return "{}";
        if (obj instanceof String s) return s;
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            throw new RuntimeException("JSON serialization failed", e);
        }
    }
}

