package com.gofoody.order;

public class CartItem {
    public long id;
    public long userId;
    public long menuItemId;
    public long restaurantId;
    public String itemName;
    public String restaurantName;
    public double price;
    public int quantity;
    public String image;

    public double total() {
        return price * quantity;
    }
}

