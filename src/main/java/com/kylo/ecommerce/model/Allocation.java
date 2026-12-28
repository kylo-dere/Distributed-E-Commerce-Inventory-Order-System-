package com.kylo.ecommerce.model;

/**
 * Part of an order assigned to one warehouse: {@code quantity} units of
 * {@code productId} will be taken from {@code warehouseId}'s fragment.
 * A single order line can produce several allocations when no single
 * warehouse holds enough stock.
 */
public record Allocation(String warehouseId, String productId, int quantity) {
}
