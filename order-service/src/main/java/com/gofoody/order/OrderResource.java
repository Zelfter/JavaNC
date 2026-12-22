package com.gofoody.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.gofoody.common.Headers;
import com.gofoody.common.JwtUtil;
import com.gofoody.common.ResilientHttpClient;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class OrderResource {
    @Inject
    OrderRepository repo;

    @ConfigProperty(name = "order.identity.url", defaultValue = "http://localhost:8081")
    String identityUrl;

    @ConfigProperty(name = "order.catalog.url", defaultValue = "http://localhost:8082")
    String catalogUrl;

    private final ResilientHttpClient http = new ResilientHttpClient();

    public static class AddCartRequest {
        public long menuItemId;
        public int quantity = 1;
    }

    public static class PlaceOrderRequest {
        public String deliveryAddress;
        public String paymentMethod = "COD";
    }

    public static class StatusUpdateRequest {
        public String status;
    }

    private JwtUtil.Claims requireAuth(HttpHeaders headers) {
        String bearer = JwtUtil.extractBearer(headers.getHeaderString(Headers.AUTHORIZATION));
        return JwtUtil.verify(bearer, Headers.jwtSecret());
    }

    @GET
    @Path("/orders/health")
    public Map<String, Object> health() {
        return Map.of("service", "order-service", "status", "UP", "orders", repo.countOrders());
    }

    @GET
    @Path("/orders/stats")
    public Map<String, Object> orderStats() {
        return Map.of("orders", repo.countOrders(), "revenue", repo.revenue());
    }

    @GET
    @Path("/stats")
    public Map<String, Object> stats(@Context HttpHeaders headers) {
        String cid = headers.getHeaderString(Headers.CORRELATION_ID);
        Map<String, String> fwd = cid == null ? Map.of() : Map.of(Headers.CORRELATION_ID, cid);
        int users = fetchInt(identityUrl + "/api/users/count", "users", "identity-service", fwd);
        int restaurants = fetchInt(catalogUrl + "/api/catalog/stats", "restaurants", "catalog-service", fwd);
        int menuItems = fetchInt(catalogUrl + "/api/catalog/stats", "menuItems", "catalog-service", fwd);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("users", users);
        m.put("restaurants", restaurants);
        m.put("menuItems", menuItems);
        m.put("orders", repo.countOrders());
        m.put("revenue", repo.revenue());
        return m;
    }

    private int fetchInt(String url, String field, String serviceKey, Map<String, String> headers) {
        try {
            HttpResponse<String> res = http.get(serviceKey, url, headers);
            if (res.statusCode() == 200) {
                JsonNode node = ResilientHttpClient.MAPPER.readTree(res.body());
                return node.path(field).asInt(0);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    @GET
    @Path("/cart")
    public Response getCart(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null) return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Unauthorized")).build();
        List<CartItem> items = repo.cart(claims.userId);
        double total = items.stream().mapToDouble(CartItem::total).sum();
        return Response.ok(Map.of("items", items, "total", total)).build();
    }

    @POST
    @Path("/cart/items")
    public Response addCart(@Context HttpHeaders headers, AddCartRequest req) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null) return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Unauthorized")).build();
        if (req == null || req.menuItemId <= 0) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "menuItemId không hợp lệ")).build();
        }
        try {
            OrderRepository.CatalogMenuSnapshot snap =
                    repo.fetchCatalogItem(req.menuItemId, headers.getHeaderString(Headers.CORRELATION_ID));
            if (snap == null || !snap.active) {
                return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Món ăn không tồn tại")).build();
            }
            repo.addToCart(claims.userId, snap, req.quantity);
            return Response.status(Response.Status.CREATED).entity(Map.of("added", true, "item", snap.name)).build();
        } catch (Exception e) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("error", "Catalog Service không khả dụng: " + e.getMessage())).build();
        }
    }

    @DELETE
    @Path("/cart/items/{id}")
    public Response removeCart(@Context HttpHeaders headers, @PathParam("id") long id) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null) return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Unauthorized")).build();
        repo.removeCart(id, claims.userId);
        return Response.ok(Map.of("removed", true)).build();
    }

    @DELETE
    @Path("/cart")
    public Response clearCart(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null) return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Unauthorized")).build();
        repo.clearCart(claims.userId);
        return Response.ok(Map.of("cleared", true)).build();
    }

    @GET
    @Path("/orders")
    public Response listOrders(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Bạn cần đăng nhập để xem đơn hàng")).build();
        }
        return Response.ok(repo.orders(claims.userId, claims.role)).build();
    }

    @POST
    @Path("/orders")
    public Response placeOrder(@Context HttpHeaders headers, PlaceOrderRequest req) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Unauthorized")).build();
        }
        if (req == null || req.deliveryAddress == null || req.deliveryAddress.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Địa chỉ giao hàng là bắt buộc")).build();
        }
        try {
            OrderRow order = repo.placeOrder(
                    claims.userId,
                    claims.fullName,
                    req.deliveryAddress.trim(),
                    req.paymentMethod == null || req.paymentMethod.isBlank() ? "COD" : req.paymentMethod.trim(),
                    headers.getHeaderString(Headers.IDEMPOTENCY_KEY),
                    headers.getHeaderString(Headers.CORRELATION_ID));
            return Response.status(Response.Status.CREATED).entity(order).build();
        } catch (IllegalStateException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("error", e.getMessage())).build();
        }
    }

    @PUT
    @Path("/orders/{id}/status")
    public Response updateStatus(@Context HttpHeaders headers, @PathParam("id") long id, StatusUpdateRequest req) {
        JwtUtil.Claims claims = requireAuth(headers);
        if (claims == null || !claims.hasRole("ADMIN", "MANAGER")) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Chỉ Manager/Admin được cập nhật trạng thái đơn")).build();
        }
        if (req == null || req.status == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Thiếu status")).build();
        }
        try {
            boolean ok = repo.updateOrderStatus(id, req.status);
            return ok ? Response.ok(Map.of("updated", true, "id", id, "status", req.status.toUpperCase())).build()
                    : Response.status(Response.Status.NOT_FOUND).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        }
    }
}

