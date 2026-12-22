package com.gofoody.webui;

import com.fasterxml.jackson.databind.JsonNode;
import com.gofoody.common.Headers;
import com.gofoody.common.JwtUtil;
import com.gofoody.common.ResilientHttpClient;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Path("/")
@Produces(MediaType.TEXT_HTML)
public class WebResource {

    @ConfigProperty(name = "webui.gateway.url", defaultValue = "http://localhost:8080")
    String gatewayUrl;

    private final ResilientHttpClient http = new ResilientHttpClient();

    private String gw(String path) {
        return gatewayUrl.replaceAll("/$", "") + path;
    }

    private String tokenFrom(HttpHeaders headers) {
        Cookie c = headers.getCookies().get(Headers.AUTH_COOKIE);
        return c == null ? null : c.getValue();
    }

    private JwtUtil.Claims current(HttpHeaders headers) {
        String token = tokenFrom(headers);
        return JwtUtil.verify(token, Headers.jwtSecret());
    }

    private Map<String, String> authHeaders(HttpHeaders headers) {
        Map<String, String> map = new LinkedHashMap<>();
        String token = tokenFrom(headers);
        if (token != null && !token.isBlank()) {
            map.put(Headers.AUTHORIZATION, "Bearer " + token);
        }
        String cid = headers.getHeaderString(Headers.CORRELATION_ID);
        if (cid != null && !cid.isBlank()) {
            map.put(Headers.CORRELATION_ID, cid);
        }
        return map;
    }

    private JsonNode getJson(String serviceKey, String path, HttpHeaders headers) {
        try {
            HttpResponse<String> res = http.get(serviceKey, gw(path), authHeaders(headers));
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                return ResilientHttpClient.MAPPER.readTree(res.body());
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private Response redirect(String path) {
        String[] parts = path.split("\\?", 2);
        if (parts.length == 1) return Response.seeOther(URI.create(path)).build();
        StringBuilder q = new StringBuilder();
        for (String param : parts[1].split("&")) {
            if (q.length() > 0) q.append('&');
            String[] kv = param.split("=", 2);
            q.append(enc(kv[0])).append('=').append(kv.length > 1 ? enc(kv[1]) : "");
        }
        return Response.seeOther(URI.create(parts[0] + "?" + q)).build();
    }

    private Response needLogin() { return redirect("/login?msg=Bạn cần đăng nhập trước"); }
    private boolean hasRole(JwtUtil.Claims u, String... roles) { return u != null && u.hasRole(roles); }

    @GET
    @Path("health")
    @Produces(MediaType.APPLICATION_JSON)
    public Map<String, Object> health() {
        return Map.of("service", "web-ui", "status", "UP", "gateway", gatewayUrl);
    }

    @GET
    public String index(@Context HttpHeaders headers, @QueryParam("q") String q) {
        JwtUtil.Claims u = current(headers);
        String path = "/api/restaurants" + (q != null && !q.isBlank() ? "?q=" + enc(q) : "");
        JsonNode list = getJson("catalog-service", path, headers);
        StringBuilder b = new StringBuilder();
        b.append("""
            <section class='hero'>
              <div><h1>Go Foody</h1><p>Hệ thống đặt đồ ăn trực tuyến theo kiến trúc Microservices trên Java Quarkus tích hợp AI RAG.</p>
              <form class='search' method='get' action='/'><input name='q' placeholder='Search restaurants...' value='%s'><button>Search</button></form></div>
            </section>
            <section class='cards three'>
              <a class='place' href='/places/TLY'><h2>TLY</h2><p>Thalassery restaurants</p></a>
              <a class='place' href='/places/KANNUR'><h2>KANNUR</h2><p>Kannur restaurants</p></a>
              <a class='place' href='/places/CALICUT'><h2>CALICUT</h2><p>Calicut restaurants</p></a>
            </section>
            <h2>Popular Restaurants</h2><section class='cards'>
            """.formatted(Html.esc(q)));
        if (list != null && list.isArray()) {
            for (JsonNode r : list) b.append(restaurantCard(r));
        } else {
            b.append("<div class='alert'>Không kết nối được Catalog Service. Vui lòng thử lại sau.</div>");
        }
        b.append("</section>");
        return Html.layout("Go Foody", u == null ? null : u.username, u == null ? null : u.role, b.toString());
    }

    @GET @Path("login")
    public String loginPage(@Context HttpHeaders headers, @QueryParam("msg") String msg) {
        JwtUtil.Claims u = current(headers);
        String body = Html.alert(msg) + """
            <section class='form-box'>
              <h1>Login</h1>
              <form method='post' action='/login'>
                <label>Username</label><input name='username' required>
                <label>Password</label><input type='password' name='password' required>
                <button>Login</button>
              </form>
              <p>Tài khoản mẫu: admin/123, manager/123456, customer/123456, kg28/Jammu@123</p>
            </section>
            """;
        return Html.layout("Login", u == null ? null : u.username, u == null ? null : u.role, body);
    }

    @POST @Path("login") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response doLogin(@FormParam("username") String username, @FormParam("password") String password) {
        try {
            HttpResponse<String> res = http.postJson("identity-service", gw("/api/auth/login"),
                    Map.of("username", username == null ? "" : username, "password", password == null ? "" : password),
                    Map.of(), false);
            if (res.statusCode() != 200) {
                return redirect("/login?msg=Sai username hoặc password");
            }
            JsonNode node = ResilientHttpClient.MAPPER.readTree(res.body());
            String token = node.path("token").asText();
            String role = node.path("user").path("role").asText("CUSTOMER");
            NewCookie cookie = new NewCookie.Builder(Headers.AUTH_COOKIE)
                    .value(token)
                    .path("/")
                    .httpOnly(true)
                    .sameSite(NewCookie.SameSite.LAX)
                    .maxAge(86400)
                    .build();
            String to = "ADMIN".equals(role) ? "/admin" : "MANAGER".equals(role) ? "/manager" : "/";
            return Response.seeOther(URI.create(to)).cookie(cookie).build();
        } catch (Exception e) {
            return redirect("/login?msg=Identity Service đang tạm ngưng");
        }
    }

    @GET @Path("logout")
    public Response logout() {
        NewCookie cookie = new NewCookie.Builder(Headers.AUTH_COOKIE).value("").path("/").maxAge(0).build();
        return Response.seeOther(URI.create("/")).cookie(cookie).build();
    }

    @GET @Path("signup")
    public String signup(@Context HttpHeaders headers, @QueryParam("msg") String msg) {
        JwtUtil.Claims u = current(headers);
        String body = Html.alert(msg) + """
            <section class='form-box'>
              <h1>Customer Signup</h1>
              <form method='post' action='/signup'>
                <label>Username</label><input name='username' required>
                <label>Password</label><input type='password' name='password' required>
                <label>Full name</label><input name='fullName' required>
                <label>Email</label><input type='email' name='email'>
                <label>Phone</label><input name='phone'>
                <button>Create account</button>
              </form>
            </section>
            """;
        return Html.layout("Signup", u == null ? null : u.username, u == null ? null : u.role, body);
    }

    @POST @Path("signup") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response signupPost(@FormParam("username") String username, @FormParam("password") String password,
                               @FormParam("fullName") String name, @FormParam("email") String email,
                               @FormParam("phone") String phone) {
        try {
            Map<String, String> body = new LinkedHashMap<>();
            body.put("username", username);
            body.put("password", password);
            body.put("fullName", name);
            body.put("email", email);
            body.put("phone", phone);
            HttpResponse<String> res = http.postJson("identity-service", gw("/api/auth/register"), body, Map.of(), false);
            if (res.statusCode() == 409) return redirect("/signup?msg=Username đã tồn tại");
            if (res.statusCode() != 201) return redirect("/signup?msg=Đăng ký thất bại");
            return redirect("/login?msg=Đăng ký thành công, hãy đăng nhập");
        } catch (Exception e) {
            return redirect("/signup?msg=Identity Service đang tạm ngưng");
        }
    }

    @GET @Path("places/{place}")
    public String place(@Context HttpHeaders headers, @PathParam("place") String place, @QueryParam("q") String q) {
        JwtUtil.Claims u = current(headers);
        String path = "/api/restaurants?place=" + enc(place.toUpperCase())
                + (q != null && !q.isBlank() ? "&q=" + enc(q) : "");
        JsonNode list = getJson("catalog-service", path, headers);
        StringBuilder b = new StringBuilder("<h1>Restaurants in " + Html.esc(place) + "</h1>");
        b.append("<form class='search'><input name='q' value='" + Html.esc(q) + "' placeholder='Search in " + Html.esc(place) + "'><button>Search</button></form><section class='cards'>");
        if (list != null && list.isArray()) {
            for (JsonNode r : list) b.append(restaurantCard(r));
        }
        b.append("</section>");
        return Html.layout(place, u == null ? null : u.username, u == null ? null : u.role, b.toString());
    }

    @GET @Path("restaurant/{id}")
    public String restaurant(@Context HttpHeaders headers, @PathParam("id") long id,
                             @QueryParam("q") String q, @QueryParam("msg") String msg) {
        JwtUtil.Claims u = current(headers);
        JsonNode r = getJson("catalog-service", "/api/restaurants/" + id, headers);
        if (r == null) return Html.layout("Not found", u == null ? null : u.username, u == null ? null : u.role, "<h1>Restaurant not found</h1>");

        StringBuilder b = new StringBuilder();
        b.append(Html.alert(msg));
        b.append("<section class='restaurant-head'><img src='" + Html.esc(Html.imgUrl(r.path("image").asText()))
                + "' onerror=\"this.src='/static/noimage.png'\"><div><h1>" + Html.esc(r.path("name").asText())
                + "</h1><p>" + Html.esc(r.path("address").asText())
                + "</p><p>⭐ " + String.format("%.1f", r.path("rating").asDouble(4.5))
                + " | " + Html.esc(r.path("place").asText()) + "</p></div></section>");
        b.append("<form class='search'><input name='q' placeholder='Search food...' value='" + Html.esc(q) + "'><button>Search</button></form><section class='cards'>");
        String menuPath = "/api/restaurants/" + id + "/menu" + (q != null && !q.isBlank() ? "?q=" + enc(q) : "");
        JsonNode menu = getJson("catalog-service", menuPath, headers);
        if (menu != null && menu.isArray()) {
            for (JsonNode m : menu) b.append(menuCard(m));
        }
        b.append("</section><h2>Reviews</h2>");
        if (u != null) {
            b.append("<form class='inline-form' method='post' action='/review'><input type='hidden' name='restaurantId' value='" + id
                    + "'><select name='rating'><option>5</option><option>4</option><option>3</option><option>2</option><option>1</option></select>"
                    + "<input name='comment' placeholder='Write review'><button>Send review</button></form>");
        }
        JsonNode reviews = getJson("review-service", "/api/reviews?restaurantId=" + id, headers);
        if (reviews != null && reviews.isArray()) {
            for (JsonNode rv : reviews) {
                b.append("<div class='review'><b>" + Html.esc(rv.path("customerName").asText()) + "</b> - "
                        + rv.path("rating").asInt() + "★<p>" + Html.esc(rv.path("comment").asText()) + "</p></div>");
            }
        }
        return Html.layout(r.path("name").asText(), u == null ? null : u.username, u == null ? null : u.role, b.toString());
    }

    @POST @Path("cart/add") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response addCart(@Context HttpHeaders headers, @FormParam("menuId") long menuId,
                            @FormParam("restaurantId") long rid) {
        if (current(headers) == null) return needLogin();
        try {
            HttpResponse<String> res = http.postJson("order-service", gw("/api/cart/items"),
                    Map.of("menuItemId", menuId, "quantity", 1), authHeaders(headers), false);
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                return redirect("/restaurant/" + rid + "?msg=Đã thêm vào giỏ hàng");
            }
            return redirect("/restaurant/" + rid + "?msg=Không thể thêm món vào giỏ");
        } catch (Exception e) {
            return redirect("/restaurant/" + rid + "?msg=Order Service đang tạm ngưng");
        }
    }

    @GET @Path("cart")
    public String cart(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (u == null) return Html.layout("Login", null, null, "<h1>Bạn cần <a href='/login'>đăng nhập</a> để xem giỏ hàng</h1>");
        JsonNode data = getJson("order-service", "/api/cart", headers);
        double total = data == null ? 0 : data.path("total").asDouble(0);
        JsonNode items = data == null ? null : data.path("items");
        StringBuilder b = new StringBuilder("<h1>Your Cart</h1><table><tr><th>Image</th><th>Food</th><th>Restaurant</th><th>Price</th><th>Qty</th><th>Total</th><th></th></tr>");
        if (items != null && items.isArray()) {
            for (JsonNode i : items) {
                double line = i.path("price").asDouble() * i.path("quantity").asInt();
                b.append("<tr><td><img class='thumb' src='" + Html.esc(Html.imgUrl(i.path("image").asText()))
                        + "' onerror=\"this.src='/static/noimage.png'\"></td><td>"
                        + Html.esc(i.path("itemName").asText()) + "</td><td>"
                        + Html.esc(i.path("restaurantName").asText()) + "</td><td>"
                        + Html.vnd(i.path("price").asDouble()) + "</td><td>"
                        + i.path("quantity").asInt() + "</td><td>" + Html.vnd(line)
                        + "</td><td><a class='danger' href='/cart/remove/" + i.path("id").asLong() + "'>Remove</a></td></tr>");
            }
        }
        b.append("</table><h2>Total: " + Html.vnd(total) + "</h2>");
        if (items != null && items.isArray() && !items.isEmpty()) {
            b.append("<a class='btn' href='/checkout'>Proceed to Payment</a>");
        }
        return Html.layout("Cart", u.username, u.role, b.toString());
    }

    @GET @Path("cart/remove/{id}")
    public Response removeCart(@Context HttpHeaders headers, @PathParam("id") long id) {
        if (current(headers) == null) return needLogin();
        try {
            http.delete("order-service", gw("/api/cart/items/" + id), authHeaders(headers));
        } catch (Exception ignored) {}
        return redirect("/cart");
    }

    @GET @Path("checkout")
    public String checkout(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (u == null) return Html.layout("Login", null, null, "<h1>Bạn cần đăng nhập</h1>");
        JsonNode data = getJson("order-service", "/api/cart", headers);
        double total = data == null ? 0 : data.path("total").asDouble(0);
        String body = """
            <section class='form-box'><h1>Payment</h1><h2>Total: %s</h2>
            <form method='post' action='/checkout'>
              <label>Delivery Address</label><textarea name='address' required></textarea>
              <label>Payment Method</label><select name='payment'><option>COD</option><option>Card</option><option>UPI</option></select>
              <button>Place Order</button>
            </form></section>
            """.formatted(Html.vnd(total));
        return Html.layout("Checkout", u.username, u.role, body);
    }

    @POST @Path("checkout") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response checkoutPost(@Context HttpHeaders headers,
                                 @FormParam("address") String address,
                                 @FormParam("payment") String payment) {
        if (current(headers) == null) return needLogin();
        try {
            Map<String, String> h = authHeaders(headers);
            h.put(Headers.IDEMPOTENCY_KEY, UUID.randomUUID().toString());
            HttpResponse<String> res = http.postJson("order-service", gw("/api/orders"),
                    Map.of("deliveryAddress", address == null ? "" : address,
                            "paymentMethod", payment == null ? "COD" : payment),
                    h, false);
            if (res.statusCode() >= 200 && res.statusCode() < 300) return redirect("/orders");
            return redirect("/cart");
        } catch (Exception e) {
            return redirect("/cart");
        }
    }

    @GET @Path("orders")
    public String orders(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (u == null) return Html.layout("Login", null, null, "<h1>Bạn cần đăng nhập</h1>");
        JsonNode list = getJson("order-service", "/api/orders", headers);
        StringBuilder b = new StringBuilder("<h1>Orders</h1><table><tr><th>ID</th><th>Customer</th><th>Restaurant</th><th>Items</th><th>Total</th><th>Payment</th><th>Status</th><th>Date</th></tr>");
        if (list != null && list.isArray()) {
            for (JsonNode o : list) {
                b.append("<tr><td>#" + o.path("id").asLong() + "</td><td>"
                        + Html.esc(o.path("customerName").asText()) + "</td><td>"
                        + Html.esc(o.path("restaurantName").asText()) + "</td><td>"
                        + Html.esc(o.path("items").asText()) + "</td><td>"
                        + Html.vnd(o.path("total").asDouble()) + "</td><td>"
                        + Html.esc(o.path("paymentMethod").asText()) + "</td><td><span class='badge'>"
                        + Html.esc(o.path("status").asText()) + "</span></td><td>"
                        + Html.esc(o.path("createdAt").asText()) + "</td></tr>");
            }
        }
        b.append("</table>");
        return Html.layout("Orders", u.username, u.role, b.toString());
    }

    @POST @Path("review") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response review(@Context HttpHeaders headers, @FormParam("restaurantId") long rid,
                           @FormParam("rating") int rating, @FormParam("comment") String comment) {
        if (current(headers) == null) return needLogin();
        try {
            http.postJson("review-service", gw("/api/reviews"),
                    Map.of("restaurantId", rid, "rating", rating, "comment", comment == null ? "" : comment),
                    authHeaders(headers), false);
        } catch (Exception ignored) {}
        return redirect("/restaurant/" + rid + "?msg=Cảm ơn bạn đã đánh giá");
    }

    @GET @Path("contact")
    public String contact(@Context HttpHeaders headers, @QueryParam("msg") String msg) {
        JwtUtil.Claims u = current(headers);
        String body = Html.alert(msg) + """
            <section class='form-box'><h1>Contact Us</h1>
            <form method='post' action='/contact'>
            <label>Name</label><input name='name' required>
            <label>Email</label><input type='email' name='email' required>
            <label>Message</label><textarea name='message' required></textarea>
            <button>Send</button></form></section>
            """;
        return Html.layout("Contact", u == null ? null : u.username, u == null ? null : u.role, body);
    }

    @POST @Path("contact") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response contactPost(@FormParam("name") String name, @FormParam("email") String email,
                                @FormParam("message") String message) {
        try {
            http.postJson("review-service", gw("/api/messages"),
                    Map.of("name", name, "email", email, "message", message), Map.of(), false);
        } catch (Exception ignored) {}
        return redirect("/contact?msg=Đã gửi liên hệ thành công");
    }

    @GET @Path("manager")
    public String manager(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "MANAGER", "ADMIN")) {
            return Html.layout("Forbidden", u == null ? null : u.username, u == null ? null : u.role,
                    "<h1>Chỉ Manager/Admin được vào trang này</h1>");
        }
        String body = """
            <h1>Manager Dashboard</h1><section class='cards three'>
            <a class='place' href='/manager/restaurants'><h2>Restaurants</h2><p>Quản lý nhà hàng</p></a>
            <a class='place' href='/manager/menu'><h2>Menu</h2><p>Thêm, sửa giá, xóa món</p></a>
            <a class='place' href='/manager/orders'><h2>Orders</h2><p>Cập nhật trạng thái đơn</p></a>
            </section>
            """;
        return Html.layout("Manager", u.username, u.role, body);
    }

    @GET @Path("manager/restaurants")
    public String manageRestaurants(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "MANAGER", "ADMIN")) return Html.layout("Forbidden", null, null, "<h1>Forbidden</h1>");
        StringBuilder b = new StringBuilder("""
            <h1>Manage Restaurants</h1><section class='form-box'><form method='post' action='/manager/restaurants'>
            <label>Name</label><input name='name' required><label>Place</label><select name='place'><option>TLY</option><option>KANNUR</option><option>CALICUT</option></select>
            <label>Address</label><input name='address'><label>Image path</label><input name='image' placeholder='/static/food.jpg'><button>Add Restaurant</button></form></section><section class='cards'>
            """);
        JsonNode list = getJson("catalog-service", "/api/restaurants", headers);
        if (list != null && list.isArray()) {
            for (JsonNode r : list) b.append(restaurantCard(r));
        }
        b.append("</section>");
        return Html.layout("Manage Restaurants", u.username, u.role, b.toString());
    }

    @POST @Path("manager/restaurants") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response addRestaurant(@Context HttpHeaders headers, @FormParam("name") String name,
                                  @FormParam("place") String place, @FormParam("address") String address,
                                  @FormParam("image") String image) {
        if (!hasRole(current(headers), "MANAGER", "ADMIN")) return redirect("/login");
        try {
            http.postJson("catalog-service", gw("/api/restaurants"),
                    Map.of("name", name, "place", place,
                            "address", address == null ? "" : address,
                            "image", image == null ? "" : image),
                    authHeaders(headers), false);
        } catch (Exception ignored) {}
        return redirect("/manager/restaurants");
    }

    @GET @Path("manager/menu")
    public String manageMenu(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "MANAGER", "ADMIN")) return Html.layout("Forbidden", null, null, "<h1>Forbidden</h1>");
        StringBuilder b = new StringBuilder("<h1>Manage Menu</h1><section class='form-box'><form method='post' action='/manager/menu'><label>Restaurant</label><select name='restaurantId'>");
        JsonNode restaurants = getJson("catalog-service", "/api/restaurants", headers);
        if (restaurants != null && restaurants.isArray()) {
            for (JsonNode r : restaurants) {
                b.append("<option value='" + r.path("id").asLong() + "'>"
                        + Html.esc(r.path("name").asText()) + " - " + Html.esc(r.path("place").asText()) + "</option>");
            }
        }
        b.append("</select><label>Food name</label><input name='name' required><label>Description</label><input name='description'><label>Price</label><input type='number' step='0.01' name='price' required><label>Image path</label><input name='image' placeholder='/static/noimage.png'><button>Add Menu Item</button></form></section><table><tr><th>Food</th><th>Restaurant</th><th>Price</th><th>Update Price</th><th>Delete</th></tr>");
        JsonNode menu = getJson("catalog-service", "/api/menu", headers);
        if (menu != null && menu.isArray()) {
            for (JsonNode m : menu) {
                b.append("<tr><td>" + Html.esc(m.path("name").asText()) + "</td><td>"
                        + Html.esc(m.path("restaurantName").asText()) + "</td><td>" + Html.vnd(m.path("price").asDouble())
                        + "</td><td><form class='mini' method='post' action='/manager/menu/price'><input type='hidden' name='id' value='" + m.path("id").asLong()
                        + "'><input type='number' step='0.01' name='price'><button>Save</button></form></td><td><a class='danger' href='/manager/menu/delete/" + m.path("id").asLong() + "'>Delete</a></td></tr>");
            }
        }
        b.append("</table>");
        return Html.layout("Manage Menu", u.username, u.role, b.toString());
    }

    @POST @Path("manager/menu") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response addMenu(@Context HttpHeaders headers, @FormParam("restaurantId") long rid,
                            @FormParam("name") String name, @FormParam("description") String desc,
                            @FormParam("price") double price, @FormParam("image") String image) {
        if (!hasRole(current(headers), "MANAGER", "ADMIN")) return redirect("/login");
        try {
            http.postJson("catalog-service", gw("/api/menu"),
                    Map.of("restaurantId", rid, "name", name,
                            "description", desc == null ? "" : desc,
                            "price", price,
                            "image", image == null ? "" : image),
                    authHeaders(headers), false);
        } catch (Exception ignored) {}
        return redirect("/manager/menu");
    }

    @POST @Path("manager/menu/price") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response price(@Context HttpHeaders headers, @FormParam("id") long id, @FormParam("price") double price) {
        if (!hasRole(current(headers), "MANAGER", "ADMIN")) return redirect("/login");
        try {
            http.putJson("catalog-service", gw("/api/menu/" + id + "/price"),
                    Map.of("price", price), authHeaders(headers), false);
        } catch (Exception ignored) {}
        return redirect("/manager/menu");
    }

    @GET @Path("manager/menu/delete/{id}")
    public Response delMenu(@Context HttpHeaders headers, @PathParam("id") long id) {
        if (!hasRole(current(headers), "MANAGER", "ADMIN")) return redirect("/login");
        try {
            http.delete("catalog-service", gw("/api/menu/" + id), authHeaders(headers));
        } catch (Exception ignored) {}
        return redirect("/manager/menu");
    }

    @GET @Path("manager/orders")
    public String managerOrders(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "MANAGER", "ADMIN")) return Html.layout("Forbidden", null, null, "<h1>Forbidden</h1>");
        JsonNode orders = getJson("order-service", "/api/orders", headers);
        StringBuilder b = new StringBuilder("<h1>Manage Orders</h1><table><tr><th>ID</th><th>Customer</th><th>Items</th><th>Total</th><th>Status</th><th>Change</th></tr>");
        if (orders != null && orders.isArray()) {
            for (JsonNode o : orders) {
                b.append("<tr><td>#" + o.path("id").asLong() + "</td><td>"
                        + Html.esc(o.path("customerName").asText()) + "</td><td>"
                        + Html.esc(o.path("items").asText()) + "</td><td>" + Html.vnd(o.path("total").asDouble())
                        + "</td><td>" + Html.esc(o.path("status").asText())
                        + "</td><td><form class='mini' method='post' action='/manager/orders/status'><input type='hidden' name='id' value='" + o.path("id").asLong()
                        + "'><select name='status'><option>PLACED</option><option>PREPARING</option><option>OUT_FOR_DELIVERY</option><option>DELIVERED</option><option>CANCELLED</option></select><button>Update</button></form></td></tr>");
            }
        }
        b.append("</table>");
        return Html.layout("Manage Orders", u.username, u.role, b.toString());
    }

    @POST @Path("manager/orders/status") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response status(@Context HttpHeaders headers, @FormParam("id") long id, @FormParam("status") String status) {
        if (!hasRole(current(headers), "MANAGER", "ADMIN")) return redirect("/login");
        try {
            http.putJson("order-service", gw("/api/orders/" + id + "/status"),
                    Map.of("status", status), authHeaders(headers), false);
        } catch (Exception ignored) {}
        return redirect("/manager/orders");
    }

    @GET @Path("admin")
    public String admin(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "ADMIN")) {
            return Html.layout("Forbidden", u == null ? null : u.username, u == null ? null : u.role,
                    "<h1>Chỉ Admin được vào trang này</h1>");
        }
        JsonNode stats = getJson("order-service", "/api/stats", headers);
        int users = stats == null ? 0 : stats.path("users").asInt(0);
        int restaurants = stats == null ? 0 : stats.path("restaurants").asInt(0);
        int menuItems = stats == null ? 0 : stats.path("menuItems").asInt(0);
        int orders = stats == null ? 0 : stats.path("orders").asInt(0);
        double revenue = stats == null ? 0 : stats.path("revenue").asDouble(0);
        String body = """
          <h1>Admin Dashboard</h1><section class='stats'>
          <div><b>%d</b><span>Users</span></div><div><b>%d</b><span>Restaurants</span></div><div><b>%d</b><span>Menu Items</span></div><div><b>%d</b><span>Orders</span></div><div><b>%s</b><span>Revenue</span></div>
          </section><section class='cards three'>
          <a class='place' href='/admin/users'><h2>Users</h2></a>
          <a class='place' href='/admin/messages'><h2>Messages</h2></a>
          <a class='place' href='/admin/notifications'><h2>Notifications</h2></a>
          <a class='place' href='/api/gateway/health'><h2>Cluster Health</h2></a>
          <a class='place' href='/swagger-ui'><h2>Swagger API</h2></a>
          </section>
          """.formatted(users, restaurants, menuItems, orders, Html.vnd(revenue));
        return Html.layout("Admin", u.username, u.role, body);
    }

    @GET @Path("admin/users")
    public String users(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "ADMIN")) return Html.layout("Forbidden", null, null, "<h1>Forbidden</h1>");
        JsonNode list = getJson("identity-service", "/api/users", headers);
        StringBuilder b = new StringBuilder("<h1>Users</h1><table><tr><th>ID</th><th>Username</th><th>Name</th><th>Email</th><th>Phone</th><th>Role</th></tr>");
        if (list != null && list.isArray()) {
            for (JsonNode x : list) {
                b.append("<tr><td>" + x.path("id").asLong() + "</td><td>"
                        + Html.esc(x.path("username").asText()) + "</td><td>"
                        + Html.esc(x.path("fullName").asText()) + "</td><td>"
                        + Html.esc(x.path("email").asText()) + "</td><td>"
                        + Html.esc(x.path("phone").asText()) + "</td><td>"
                        + Html.esc(x.path("role").asText()) + "</td></tr>");
            }
        }
        b.append("</table>");
        return Html.layout("Users", u.username, u.role, b.toString());
    }

    @GET @Path("admin/messages")
    public String messages(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "ADMIN")) return Html.layout("Forbidden", null, null, "<h1>Forbidden</h1>");
        JsonNode list = getJson("review-service", "/api/messages", headers);
        StringBuilder b = new StringBuilder("<h1>Messages</h1><table><tr><th>Name</th><th>Email</th><th>Message</th><th>Response</th></tr>");
        if (list != null && list.isArray()) {
            for (JsonNode m : list) {
                b.append("<tr><td>" + Html.esc(m.path("name").asText()) + "</td><td>"
                        + Html.esc(m.path("email").asText()) + "</td><td>"
                        + Html.esc(m.path("message").asText())
                        + "</td><td><form class='mini' method='post' action='/admin/messages/respond'><input type='hidden' name='id' value='" + m.path("id").asLong()
                        + "'><input name='response' value='" + Html.esc(m.path("response").asText("")) + "'><button>Reply</button></form></td></tr>");
            }
        }
        b.append("</table>");
        return Html.layout("Messages", u.username, u.role, b.toString());
    }

    @POST @Path("admin/messages/respond") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response respond(@Context HttpHeaders headers, @FormParam("id") long id, @FormParam("response") String response) {
        if (!hasRole(current(headers), "ADMIN")) return redirect("/login");
        try {
            http.putJson("review-service", gw("/api/messages/" + id + "/respond"),
                    Map.of("response", response == null ? "" : response), authHeaders(headers), false);
        } catch (Exception ignored) {}
        return redirect("/admin/messages");
    }

    @GET @Path("admin/notifications")
    public String notifications(@Context HttpHeaders headers) {
        JwtUtil.Claims u = current(headers);
        if (!hasRole(u, "ADMIN", "MANAGER")) return Html.layout("Forbidden", null, null, "<h1>Forbidden</h1>");
        JsonNode list = getJson("review-service", "/api/notifications", headers);
        StringBuilder b = new StringBuilder("<h1>Order Notifications (Outbox Events)</h1><table><tr><th>ID</th><th>Title</th><th>Content</th><th>Time</th></tr>");
        if (list != null && list.isArray()) {
            for (JsonNode n : list) {
                b.append("<tr><td>" + n.path("id").asLong() + "</td><td><b>"
                        + Html.esc(n.path("title").asText()) + "</b></td><td>"
                        + Html.esc(n.path("content").asText()) + "</td><td>"
                        + Html.esc(n.path("createdAt").asText()) + "</td></tr>");
            }
        }
        b.append("</table>");
        return Html.layout("Notifications", u.username, u.role, b.toString());
    }

    private String restaurantCard(JsonNode r) {
        return "<article class='card'><img src='" + Html.esc(Html.imgUrl(r.path("image").asText()))
                + "' onerror=\"this.src='/static/noimage.png'\"><h3>" + Html.esc(r.path("name").asText())
                + "</h3><p>" + Html.esc(r.path("address").asText())
                + "</p><p>" + Html.esc(r.path("place").asText()) + " | ⭐ "
                + String.format("%.1f", r.path("rating").asDouble(4.5))
                + "</p><a class='btn' href='/restaurant/" + r.path("id").asLong() + "'>View Menu</a></article>";
    }

    private String menuCard(JsonNode m) {
        return "<article class='card'><img src='" + Html.esc(Html.imgUrl(m.path("image").asText()))
                + "' onerror=\"this.src='/static/noimage.png'\"><h3>" + Html.esc(m.path("name").asText())
                + "</h3><p>" + Html.esc(m.path("description").asText())
                + "</p><p><b>" + Html.vnd(m.path("price").asDouble())
                + "</b></p><form method='post' action='/cart/add'><input type='hidden' name='menuId' value='" + m.path("id").asLong()
                + "'><input type='hidden' name='restaurantId' value='" + m.path("restaurantId").asLong()
                + "'><button>Add to Cart</button></form></article>";
    }
}

