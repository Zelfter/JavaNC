package com.gofoody.review;

import com.gofoody.common.Events;
import com.gofoody.common.Headers;
import com.gofoody.common.JwtUtil;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.List;
import java.util.Map;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ReviewResource {
    @Inject
    ReviewRepository repo;

    public static class ReviewRequest {
        public long restaurantId;
        public int rating;
        public String comment;
    }

    public static class MessageRequest {
        public String name;
        public String email;
        public String message;
    }

    public static class RespondRequest {
        public String response;
    }

    private JwtUtil.Claims verifyAuth(HttpHeaders headers) {
        String bearer = JwtUtil.extractBearer(headers.getHeaderString(Headers.AUTHORIZATION));
        return JwtUtil.verify(bearer, Headers.jwtSecret());
    }

    @GET
    @Path("/api/reviews/health")
    public Map<String, Object> health() {
        return Map.of("service", "review-service", "status", "UP", "reviews", repo.countReviews());
    }

    @GET
    @Path("/api/reviews")
    public List<ReviewRow> reviews(@QueryParam("restaurantId") @DefaultValue("0") long restaurantId) {
        return repo.reviews(restaurantId);
    }

    @GET
    @Path("/api/reviews/summary")
    public Map<String, Double> summary() {
        return repo.ratingSummary();
    }

    @POST
    @Path("/api/reviews")
    public Response addReview(@Context HttpHeaders headers, ReviewRequest req) {
        JwtUtil.Claims claims = verifyAuth(headers);
        if (claims == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Bạn cần đăng nhập")).build();
        }
        if (req == null || req.restaurantId <= 0 || req.rating < 1 || req.rating > 5) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "restaurantId hoặc rating (1-5) không hợp lệ")).build();
        }
        repo.addReview(claims.userId, claims.fullName, req.restaurantId, req.rating, req.comment);
        return Response.status(Response.Status.CREATED).entity(Map.of("created", true)).build();
    }

    @GET
    @Path("/api/messages")
    public Response messages(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = verifyAuth(headers);
        if (claims == null || !claims.hasRole("ADMIN")) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("error", "Chỉ Admin được phép")).build();
        }
        return Response.ok(repo.messages()).build();
    }

    @POST
    @Path("/api/messages")
    public Response sendMessage(MessageRequest req) {
        if (req == null || req.name == null || req.email == null || req.message == null || req.message.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Thiếu thông tin liên hệ")).build();
        }
        repo.addMessage(req.name.trim(), req.email.trim(), req.message.trim());
        return Response.status(Response.Status.CREATED).entity(Map.of("sent", true)).build();
    }

    @PUT
    @Path("/api/messages/{id}/respond")
    public Response respond(@Context HttpHeaders headers, @PathParam("id") long id, RespondRequest req) {
        JwtUtil.Claims claims = verifyAuth(headers);
        if (claims == null || !claims.hasRole("ADMIN")) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("error", "Chỉ Admin được phép")).build();
        }
        if (req == null || req.response == null || req.response.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Thiếu nội dung phản hồi")).build();
        }
        boolean ok = repo.respondMessage(id, req.response.trim());
        return ok ? Response.ok(Map.of("updated", true)).build()
                : Response.status(Response.Status.NOT_FOUND).build();
    }

    @GET
    @Path("/api/notifications")
    public Response notifications(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = verifyAuth(headers);
        if (claims == null || !claims.hasRole("ADMIN", "MANAGER")) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("error", "Forbidden")).build();
        }
        return Response.ok(repo.notifications()).build();
    }

    @POST
    @Path("/internal/events/order-placed")
    public Response onOrderPlaced(@Context HttpHeaders headers, Events.OrderPlacedEvent ev) {
        String token = headers.getHeaderString(Headers.INTERNAL_TOKEN);
        if (!Headers.internalToken().equals(token)) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Invalid internal token")).build();
        }
        if (ev == null || ev.eventId == null || ev.eventId.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).build();
        }
        String title = "Đơn hàng mới #" + ev.orderId;
        String content = "Khách " + (ev.customerName == null ? ("#" + ev.userId) : ev.customerName)
                + " đặt " + ev.items + " (" + ev.restaurantName + ") — " + formatVnd(ev.total)
                + " [" + ev.paymentMethod + "]";
        boolean fresh = repo.recordOrderNotificationIdempotent(ev.eventId, title, content);
        return Response.ok(Map.of("processed", fresh, "eventId", ev.eventId)).build();
    }

    private static String formatVnd(double amount) {
        return String.format(java.util.Locale.US, "%,.0f VNĐ", amount).replace(',', '.');
    }
}

