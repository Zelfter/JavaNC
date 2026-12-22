package com.gofoody.identity;

import com.gofoody.common.Headers;
import com.gofoody.common.JwtUtil;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.LinkedHashMap;
import java.util.Map;

@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class IdentityResource {
    @Inject
    IdentityRepository repo;

    @ConfigProperty(name = "identity.jwt.ttl.seconds", defaultValue = "86400")
    long jwtTtlSeconds;

    public static class LoginRequest {
        public String username;
        public String password;
    }

    public static class RegisterRequest {
        public String username;
        public String password;
        public String fullName;
        public String email;
        public String phone;
    }

    private JwtUtil.Claims verifyAuth(HttpHeaders headers) {
        String bearer = JwtUtil.extractBearer(headers.getHeaderString(Headers.AUTHORIZATION));
        return JwtUtil.verify(bearer, Headers.jwtSecret());
    }

    @GET
    @Path("/auth/health")
    public Map<String, Object> health() {
        return Map.of("service", "identity-service", "status", "UP", "users", repo.countUsers());
    }

    @POST
    @Path("/auth/login")
    public Response login(LoginRequest req) {
        if (req == null || req.username == null || req.password == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Thiếu username hoặc password")).build();
        }
        User u = repo.authenticate(req.username, req.password);
        if (u == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Sai username hoặc password")).build();
        }
        String token = JwtUtil.sign(u.id, u.username, u.role, u.fullName, Headers.jwtSecret(), jwtTtlSeconds);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", token);
        body.put("tokenType", "Bearer");
        body.put("expiresIn", jwtTtlSeconds);
        body.put("user", u);
        return Response.ok(body).build();
    }

    @POST
    @Path("/auth/register")
    public Response register(RegisterRequest req) {
        if (req == null || req.username == null || req.username.isBlank()
                || req.password == null || req.password.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Username và password là bắt buộc")).build();
        }
        if (repo.usernameExists(req.username)) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(Map.of("error", "Username đã tồn tại")).build();
        }
        User u = repo.register(req.username, req.password, req.fullName, req.email, req.phone, "CUSTOMER");
        return Response.status(Response.Status.CREATED).entity(u).build();
    }

    @GET
    @Path("/auth/me")
    public Response me(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = verifyAuth(headers);
        if (claims == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(Map.of("error", "Unauthorized")).build();
        }
        User u = repo.findById(claims.userId);
        if (u == null) {
            return Response.status(Response.Status.NOT_FOUND)
                    .entity(Map.of("error", "User not found")).build();
        }
        return Response.ok(u).build();
    }

    @GET
    @Path("/users")
    public Response listUsers(@Context HttpHeaders headers) {
        JwtUtil.Claims claims = verifyAuth(headers);
        if (claims == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Unauthorized")).build();
        }
        if (!claims.hasRole("ADMIN")) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("error", "Chỉ Admin được phép")).build();
        }
        return Response.ok(repo.findAll()).build();
    }

    @GET
    @Path("/users/{id}")
    public Response getUser(@Context HttpHeaders headers, @PathParam("id") long id) {
        String internal = headers.getHeaderString(Headers.INTERNAL_TOKEN);
        JwtUtil.Claims claims = verifyAuth(headers);
        boolean isInternal = Headers.internalToken().equals(internal);
        if (!isInternal && (claims == null || (!claims.hasRole("ADMIN") && claims.userId != id))) {
            return Response.status(Response.Status.FORBIDDEN).entity(Map.of("error", "Forbidden")).build();
        }
        User u = repo.findById(id);
        return u == null ? Response.status(Response.Status.NOT_FOUND).build() : Response.ok(u).build();
    }

    @GET
    @Path("/users/count")
    public Map<String, Object> count() {
        return Map.of("users", repo.countUsers());
    }
}

