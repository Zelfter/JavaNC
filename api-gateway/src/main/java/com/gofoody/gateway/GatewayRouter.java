package com.gofoody.gateway;

import com.gofoody.common.Headers;
import com.gofoody.common.JwtUtil;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Go Foody API Gateway (Single Public Entry Point on port 8080).
 * - Routes /api/** to domain microservices
 * - Routes / and /static/** to web-ui
 * - Blocks /internal/** from external clients
 * - Verifies JWT (Bearer or HttpOnly cookie) and propagates X-User-* + X-Correlation-Id
 * - Applies per-IP rate limiting
 */
@ApplicationScoped
public class GatewayRouter {
    private static final Logger LOG = Logger.getLogger(GatewayRouter.class.getName());
    private static final Set<String> HOP_BY_HOP = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailer", "transfer-encoding", "upgrade", "host", "content-length", "expect"
    );

    @ConfigProperty(name = "gateway.identity.url", defaultValue = "http://localhost:8081")
    String identityUrl;
    @ConfigProperty(name = "gateway.catalog.url", defaultValue = "http://localhost:8082")
    String catalogUrl;
    @ConfigProperty(name = "gateway.order.url", defaultValue = "http://localhost:8083")
    String orderUrl;
    @ConfigProperty(name = "gateway.review.url", defaultValue = "http://localhost:8084")
    String reviewUrl;
    @ConfigProperty(name = "gateway.chatbot.url", defaultValue = "http://localhost:8085")
    String chatbotUrl;
    @ConfigProperty(name = "gateway.webui.url", defaultValue = "http://localhost:8086")
    String webuiUrl;
    @ConfigProperty(name = "gateway.ratelimit.per-minute", defaultValue = "600")
    int rateLimitPerMinute;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private static final class WindowCounter {
        volatile long windowStartMs = System.currentTimeMillis();
        final AtomicInteger count = new AtomicInteger(0);
    }

    private final Map<String, WindowCounter> rateCounters = new ConcurrentHashMap<>();

    void register(@Observes Router router) {
        router.route().order(-100).handler(this::handle);
    }

    private boolean isGatewayOwned(String path) {
        return path.startsWith("/q/") || path.startsWith("/swagger-ui")
                || path.startsWith("/openapi") || path.startsWith("/api/gateway/");
    }

    private void handle(RoutingContext ctx) {
        String path = ctx.normalizedPath();
        if (isGatewayOwned(path)) {
            ctx.next();
            return;
        }

        if (path.startsWith("/internal/")) {
            sendJsonError(ctx.response(), 403, "Internal endpoint is forbidden via API Gateway");
            return;
        }

        if (!path.startsWith("/static/")) {
            String ip = ctx.request().remoteAddress() != null
                    ? ctx.request().remoteAddress().host() : "unknown";
            if (!allowRequest(ip)) {
                sendJsonError(ctx.response(), 429, "Too Many Requests - Rate limit exceeded");
                return;
            }
        }

        String method = ctx.request().method().name();
        if ("GET".equals(method) || "HEAD".equals(method) || ctx.request().isEnded()) {
            dispatch(ctx, path, new byte[0]);
        } else {
            Buffer acc = Buffer.buffer();
            ctx.request().handler(acc::appendBuffer);
            ctx.request().endHandler(v -> dispatch(ctx, path, acc.getBytes()));
            ctx.request().exceptionHandler(err -> {
                if (!ctx.response().ended()) {
                    sendJsonError(ctx.response(), 400, "Failed to read request body: " + err.getMessage());
                }
            });
            ctx.request().resume();
        }
    }

    private void dispatch(RoutingContext ctx, String path, byte[] bodyBytes) {
        HttpServerRequest inReq = ctx.request();
        String targetBase = resolveUpstream(path);

        String cid = inReq.getHeader(Headers.CORRELATION_ID);
        if (cid == null || cid.isBlank()) {
            cid = UUID.randomUUID().toString();
        }
        final String correlationId = cid;

        String token = JwtUtil.extractBearer(inReq.getHeader(Headers.AUTHORIZATION));
        if (token == null) {
            io.vertx.core.http.Cookie ck = inReq.getCookie(Headers.AUTH_COOKIE);
            if (ck != null) token = ck.getValue();
        }
        JwtUtil.Claims claims = JwtUtil.verify(token, Headers.jwtSecret());

        if (path.equals("/api/chatbot/refresh")
                && (claims == null || !claims.hasRole("ADMIN", "MANAGER"))) {
            sendJsonError(ctx.response(), 403, "Chỉ Admin/Manager được làm mới chỉ mục RAG");
            return;
        }

        // Snapshot request metadata on the event-loop thread
        String query = inReq.query();
        String fullUrl = targetBase.replaceAll("/$", "")
                + inReq.path()
                + (query != null && !query.isEmpty() ? "?" + query : "");
        String method = inReq.method().name();

        Map<String, String> outHeaders = new LinkedHashMap<>();
        inReq.headers().forEach((k, v) -> {
            String lk = k.toLowerCase(Locale.ROOT);
            if (!HOP_BY_HOP.contains(lk)
                    && !lk.equals("x-user-id")
                    && !lk.equals("x-user-name")
                    && !lk.equals("x-user-role")) {
                outHeaders.put(k, v);
            }
        });
        outHeaders.put(Headers.CORRELATION_ID, correlationId);
        if (token != null && !token.isBlank() && inReq.getHeader(Headers.AUTHORIZATION) == null) {
            outHeaders.put(Headers.AUTHORIZATION, "Bearer " + token);
        }
        if (claims != null) {
            outHeaders.put(Headers.USER_ID, String.valueOf(claims.userId));
            outHeaders.put(Headers.USER_NAME, claims.username);
            outHeaders.put(Headers.USER_ROLE, claims.role);
        }

        // Execute HTTP call on worker thread, write response back on event-loop thread
        ctx.vertx().<HttpResponse<byte[]>>executeBlocking(() -> {
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(fullUrl))
                    .timeout(Duration.ofSeconds(30));
            outHeaders.forEach(rb::header);
            if (bodyBytes.length > 0 && !"GET".equals(method) && !"HEAD".equals(method)) {
                rb.method(method, HttpRequest.BodyPublishers.ofByteArray(bodyBytes));
            } else {
                rb.method(method, HttpRequest.BodyPublishers.noBody());
            }
            return http.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());
        }, false).onComplete(ar -> {
            HttpServerResponse outRes = ctx.response();
            if (outRes.ended()) return;
            if (ar.failed()) {
                Throwable err = ar.cause();
                LOG.log(Level.WARNING, "Gateway proxy error for " + method + " " + fullUrl, err);
                sendJsonError(outRes, 502, "Upstream service unavailable: " + err.getMessage());
                return;
            }
            HttpResponse<byte[]> upstreamRes = ar.result();
            outRes.setStatusCode(upstreamRes.statusCode());
            upstreamRes.headers().map().forEach((k, vals) -> {
                String lk = k.toLowerCase(Locale.ROOT);
                if (HOP_BY_HOP.contains(lk)) return;
                for (String val : vals) {
                    outRes.headers().add(k, val);
                }
            });
            outRes.putHeader(Headers.CORRELATION_ID, correlationId);
            byte[] resBody = upstreamRes.body() == null ? new byte[0] : upstreamRes.body();
            outRes.end(Buffer.buffer(resBody));
        });
    }

    private String resolveUpstream(String path) {
        if (path.startsWith("/api/auth") || path.startsWith("/api/users")) return identityUrl;
        if (path.startsWith("/api/restaurants") || path.startsWith("/api/menu") || path.startsWith("/api/catalog")) return catalogUrl;
        if (path.startsWith("/api/cart") || path.startsWith("/api/orders") || path.startsWith("/api/stats")) return orderUrl;
        if (path.startsWith("/api/reviews") || path.startsWith("/api/messages") || path.startsWith("/api/notifications")) return reviewUrl;
        if (path.startsWith("/api/chatbot")) return chatbotUrl;
        return webuiUrl;
    }

    private boolean allowRequest(String ip) {
        long now = System.currentTimeMillis();
        WindowCounter wc = rateCounters.computeIfAbsent(ip, k -> new WindowCounter());
        if (now - wc.windowStartMs > 60_000L) {
            wc.windowStartMs = now;
            wc.count.set(0);
        }
        return wc.count.incrementAndGet() <= rateLimitPerMinute;
    }

    private void sendJsonError(HttpServerResponse res, int status, String message) {
        if (res.ended()) return;
        res.setStatusCode(status);
        res.putHeader("Content-Type", "application/json; charset=utf-8");
        String safe = (message == null ? "" : message).replace("\\", "\\\\").replace("\"", "\\\"");
        res.end("{\"error\":\"" + safe + "\",\"status\":" + status + "}");
    }
}
