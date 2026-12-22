package com.gofoody.common;

/**
 * Integration event payloads exchanged asynchronously via Transactional Outbox.
 */
public final class Events {
    private Events() {}

    public static class MenuItemChangedEvent {
        public String eventId;
        public String action; // CREATED, UPDATED_PRICE, DELETED
        public long menuItemId;
        public long restaurantId;
        public String name;
        public double price;
        public String occurredAt;
    }

    public static class OrderPlacedEvent {
        public String eventId;
        public long orderId;
        public long userId;
        public String customerName;
        public String restaurantName;
        public String items;
        public double total;
        public String paymentMethod;
        public String occurredAt;
    }
}

