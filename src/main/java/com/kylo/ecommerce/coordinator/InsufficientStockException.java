package com.kylo.ecommerce.coordinator;

/**
 * Thrown when the distributed stock query shows that all warehouses
 * together cannot fulfil an order. No transaction is started, so no
 * node's inventory changes.
 */
public class InsufficientStockException extends Exception {
    public InsufficientStockException(String message) {
        super(message);
    }
}
