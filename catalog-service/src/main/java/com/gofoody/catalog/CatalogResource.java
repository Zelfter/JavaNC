package com.gofoody.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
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
import java.util.List;
import java.util.Map;

@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class CatalogResource {
    @Inject
    CatalogRepository repo;

    @ConfigProperty(name = "catalog.review.url", defaultValue = "http://localhost:8084")
    String reviewUrl;

    private final ResilientHttpClient http = new ResilientHttpClient();

    public static class RestaurantRequest {
        public String name;
        public String place;
        public String address;
        public String image;
    }

    public static class MenuItemRequest {
        public long restaurantId;
        public String name;
        public String description;
        public double price;
        public String image;
    }

    public static class PriceUpdateRequest {
        public double price;
    }

    private JwtUtil.Claims requireManagerOrAdmin(HttpHeaders headers) {
        String bearer = JwtUtil.extractBearer(headers.getHeaderString(Headers.AUTHORIZATION));
        JwtUtil.Claims claims = JwtUtil.verify(bearer, Headers.jwtSecret());
        if (claims != null && claims.hasRole("ADMIN", "MANAGER")) {
            return claims;
        }
        return null;
    }

    private Map<String, Double> fetchRatingOverrides() {
        try {
            HttpResponse<String> res = http.get(
                    "review-service",
                    reviewUrl.replaceAll("/$", "") + "/api/reviews/summary",
                    Map.of());
            if (res.statusCode() == 200) {
                return ResilientHttpClient.MAPPER.readValue(
                        res.body(), new TypeReference<Map<String, Double>>() {});
            }
        } catch (Exception ignored) {
            // Fallback gracefully to stored default ratings
        }
        return Map.of();
    }

    private void applyRating(Restaurant r, Map<String, Double> overrides) {
        Double avg = overrides.get(String.valueOf(r.id));
        if (avg != null && avg > 0) {
            r.rating = Math.round(avg * 10.0) / 10.0;
        }
    }

    @GET
    @Path("/catalog/health")
    public Map<String, Object> health() {
        return Map.of(
                "service", "catalog-service",
                "status", "UP",
                "restaurants", repo.countTable("restaurants"),
                "menuItems", repo.countTable("menu_items"));
    }

    @GET
    @Path("/catalog/stats")
    public Map<String, Object> stats() {
        return Map.of(
                "restaurants", repo.countTable("restaurants"),
                "menuItems", repo.countTable("menu_items"));
    }

    @GET
    @Path("/restaurants")
    public List<Restaurant> restaurants(@QueryParam("place") String place, @QueryParam("q") String q) {
        List<Restaurant> list = repo.restaurants(place, q);
        Map<String, Double> overrides = fetchRatingOverrides();
        if (!overrides.isEmpty()) {
            list.forEach(r -> applyRating(r, overrides));
        }
        return list;
    }

    @GET
    @Path("/restaurants/{id}")
    public Response restaurant(@PathParam("id") long id) {
        Restaurant r = repo.restaurant(id);
        if (r == null) return Response.status(Response.Status.NOT_FOUND).build();
        applyRating(r, fetchRatingOverrides());
        return Response.ok(r).build();
    }

    @POST
    @Path("/restaurants")
    public Response addRestaurant(@Context HttpHeaders headers, RestaurantRequest req) {
        JwtUtil.Claims claims = requireManagerOrAdmin(headers);
        if (claims == null) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Chỉ Manager/Admin được phép")).build();
        }
        if (req == null || req.name == null || req.name.isBlank() || req.place == null || req.place.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Tên và khu vực là bắt buộc")).build();
        }
        Restaurant created = repo.addRestaurant(req.name, req.place, req.address, req.image, claims.userId);
        return Response.status(Response.Status.CREATED).entity(created).build();
    }

    @GET
    @Path("/restaurants/{id}/menu")
    public List<MenuItem> restaurantMenu(@PathParam("id") long id, @QueryParam("q") String q) {
        return repo.menu(id, q, null, null, null);
    }

    @GET
    @Path("/menu")
    public List<MenuItem> menu(@QueryParam("restaurantId") @DefaultValue("0") long restaurantId,
                               @QueryParam("q") String q,
                               @QueryParam("place") String place,
                               @QueryParam("minPrice") Double minPrice,
                               @QueryParam("maxPrice") Double maxPrice) {
        return repo.menu(restaurantId, q, place, minPrice, maxPrice);
    }

    @GET
    @Path("/menu/{id}")
    public Response menuItem(@PathParam("id") long id) {
        MenuItem m = repo.menuItem(id);
        return m == null ? Response.status(Response.Status.NOT_FOUND).build() : Response.ok(m).build();
    }

    @POST
    @Path("/menu")
    public Response addMenu(@Context HttpHeaders headers, MenuItemRequest req) {
        JwtUtil.Claims claims = requireManagerOrAdmin(headers);
        if (claims == null) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Chỉ Manager/Admin được phép")).build();
        }
        if (req == null || req.name == null || req.name.isBlank() || req.price <= 0) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Thông tin món ăn không hợp lệ")).build();
        }
        if (repo.restaurant(req.restaurantId) == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Nhà hàng không tồn tại")).build();
        }
        MenuItem created = repo.addMenu(req.restaurantId, req.name, req.description, req.price, req.image);
        return Response.status(Response.Status.CREATED).entity(created).build();
    }

    @PUT
    @Path("/menu/{id}/price")
    public Response updatePrice(@Context HttpHeaders headers, @PathParam("id") long id, PriceUpdateRequest req) {
        if (requireManagerOrAdmin(headers) == null) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Chỉ Manager/Admin được phép")).build();
        }
        if (req == null || req.price <= 0) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Giá phải > 0")).build();
        }
        boolean ok = repo.updatePrice(id, req.price);
        return ok ? Response.ok(Map.of("updated", true, "id", id, "price", req.price)).build()
                : Response.status(Response.Status.NOT_FOUND).build();
    }

    @DELETE
    @Path("/menu/{id}")
    public Response deleteMenu(@Context HttpHeaders headers, @PathParam("id") long id) {
        if (requireManagerOrAdmin(headers) == null) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Chỉ Manager/Admin được phép")).build();
        }
        boolean ok = repo.deleteMenu(id);
        return ok ? Response.ok(Map.of("deleted", true, "id", id)).build()
                : Response.status(Response.Status.NOT_FOUND).build();
    }
}

