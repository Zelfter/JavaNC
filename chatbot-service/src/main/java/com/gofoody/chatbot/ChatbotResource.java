package com.gofoody.chatbot;

import com.gofoody.common.Events;
import com.gofoody.common.Headers;
import com.gofoody.common.JwtUtil;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ChatbotResource {
    @Inject
    RagService rag;

    @Inject
    ChatbotConfig config;

    @POST
    @Path("/api/chatbot/ask")
    public ChatbotModels.ChatResponse ask(ChatbotModels.ChatRequest request) {
        ChatbotModels.ChatResponse resp = new ChatbotModels.ChatResponse();
        if (request == null || request.question == null || request.question.isBlank()) {
            resp.error = "Vui lòng nhập câu hỏi.";
            resp.answer = "Bạn chưa nhập câu hỏi. Hãy thử: \"Có món gà nào dưới 200 không?\".";
            resp.products = List.of();
            resp.retrieved = 0;
            resp.usedLlm = false;
            return resp;
        }
        try {
            return rag.ask(request.question.trim());
        } catch (Exception e) {
            resp.error = "Lỗi xử lý: " + e.getMessage();
            resp.answer = "Xin lỗi, đã có lỗi xảy ra. Vui lòng thử lại sau.";
            resp.products = List.of();
            resp.retrieved = 0;
            resp.usedLlm = false;
            return resp;
        }
    }

    @POST
    @Path("/api/chatbot/refresh")
    public Response refresh(@Context HttpHeaders headers) {
        String bearer = JwtUtil.extractBearer(headers.getHeaderString(Headers.AUTHORIZATION));
        JwtUtil.Claims claims = JwtUtil.verify(bearer, Headers.jwtSecret());
        String internal = headers.getHeaderString(Headers.INTERNAL_TOKEN);
        boolean allowed = Headers.internalToken().equals(internal)
                || (claims != null && claims.hasRole("ADMIN", "MANAGER"));
        if (!allowed) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Chỉ Admin/Manager được làm mới chỉ mục RAG")).build();
        }
        try {
            int n = rag.refresh();
            return Response.ok(Map.of("status", "ok", "indexed", n, "llmEnabled", config.hasApiKey())).build();
        } catch (Exception e) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("status", "error", "message", e.getMessage())).build();
        }
    }

    @GET
    @Path("/api/chatbot/health")
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("service", "chatbot-service");
        m.put("status", "UP");
        m.put("llmEnabled", config.hasApiKey());
        m.put("llmModel", config.model());
        m.put("storeSize", rag.storeSize());
        m.put("topK", config.topK());
        m.put("embedding", "TF-IDF + SearchFilter (in-memory)");
        m.put("lastSync", rag.lastSync());
        if (rag.lastSyncError() != null) m.put("lastSyncError", rag.lastSyncError());
        return m;
    }

    @POST
    @Path("/internal/events/menu-changed")
    public Response onMenuChanged(@Context HttpHeaders headers, Events.MenuItemChangedEvent ev) {
        String token = headers.getHeaderString(Headers.INTERNAL_TOKEN);
        if (!Headers.internalToken().equals(token)) {
            return Response.status(Response.Status.UNAUTHORIZED).entity(Map.of("error", "Invalid internal token")).build();
        }
        try {
            boolean fresh = rag.handleMenuChanged(ev == null ? null : ev.eventId);
            return Response.ok(Map.of("processed", fresh, "storeSize", rag.storeSize())).build();
        } catch (Exception e) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("error", e.getMessage())).build();
        }
    }
}

