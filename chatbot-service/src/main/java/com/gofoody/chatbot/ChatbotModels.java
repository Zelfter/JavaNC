package com.gofoody.chatbot;

import java.util.List;

public class ChatbotModels {
    public static class ChatRequest {
        public String question;
    }

    public static class ProductRef {
        public long id;
        public String name;
        public String restaurant;
        public String place;
        public double price;
        public String description;
        public String image;
        public String link;
        public double score;

        public static ProductRef of(MenuItemDto m, double score) {
            ProductRef r = new ProductRef();
            r.id = m.id;
            r.name = m.name;
            r.restaurant = m.restaurantName;
            r.place = m.place;
            r.price = m.price;
            r.description = m.description;
            r.image = m.image;
            r.link = "/restaurant/" + m.restaurantId;
            r.score = Math.round(score * 1000.0) / 1000.0;
            return r;
        }
    }

    public static class ChatResponse {
        public String answer;
        public boolean usedLlm;
        public int retrieved;
        public List<ProductRef> products;
        public String error;
    }
}

