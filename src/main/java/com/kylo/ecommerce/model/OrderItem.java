package com.kylo.ecommerce.model;

/** One line of a customer order: a product and how many units are wanted. */
public record OrderItem(String productId, int quantity) {
    public OrderItem {
        if (productId == null || productId.isBlank()) {
            throw new IllegalArgumentException("productId must not be blank");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
    }
}
