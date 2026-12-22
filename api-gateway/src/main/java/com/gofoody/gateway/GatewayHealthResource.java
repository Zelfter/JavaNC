package com.gofoody.gateway;

import com.gofoody.common.ResilientHttpClient;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Gateway health & route overview endpoints (exposed at /api/gateway/*).
 */
@Path("/api/gateway")
@Produces(MediaType.APPLICATION_JSON)
public class GatewayHealthResource {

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

    private final ResilientHttpClient http = new ResilientHttpClient(
            Duration.ofSeconds(1), Duration.ofSeconds(2), 0, 3, 5_000L);

    @GET
    @Path("/health")
    public Map<String, Object> health() {
        Map<String, Object> services = new LinkedHashMap<>();
        services.put("identity-service", check("identity-service", identityUrl + "/api/auth/health"));
        services.put("catalog-service", check("catalog-service", catalogUrl + "/api/catalog/health"));
        services.put("order-service", check("order-service", orderUrl + "/api/orders/health"));
        services.put("review-service", check("review-service", reviewUrl + "/api/reviews/health"));
        services.put("chatbot-service", check("chatbot-service", chatbotUrl + "/api/chatbot/health"));
        services.put("web-ui", check("web-ui", webuiUrl + "/health"));

        boolean allUp = services.values().stream()
                .allMatch(v -> "UP".equals(((Map<?, ?>) v).get("status")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("gateway", "UP");
        out.put("overall", allUp ? "UP" : "DEGRADED");
        out.put("services", services);
        return out;
    }

    @GET
    @Path("/routes")
    public Map<String, String> routes() {
        Map<String, String> r = new LinkedHashMap<>();
        r.put("/api/auth/**, /api/users/**", identityUrl);
        r.put("/api/restaurants/**, /api/menu/**, /api/catalog/**", catalogUrl);
        r.put("/api/cart/**, /api/orders/**, /api/stats", orderUrl);
        r.put("/api/reviews/**, /api/messages/**, /api/notifications/**", reviewUrl);
        r.put("/api/chatbot/**", chatbotUrl);
        r.put("/**, /static/**", webuiUrl);
        return r;
    }

    private Map<String, Object> check(String key, String url) {
        try {
            HttpResponse<String> res = http.get(key, url, Map.of());
            return Map.of("status", res.statusCode() == 200 ? "UP" : "DOWN", "httpStatus", res.statusCode());
        } catch (Exception e) {
            return Map.of("status", "DOWN", "error", e.getMessage());
        }
    }
}

