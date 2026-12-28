package com.kylo.ecommerce.coordinator;

/**
 * Thrown when 2-Phase Commit aborts: a participant voted NO or could not
 * be reached during PREPARE. The coordinator sends ABORT to every node
 * that had voted YES, so all reservations are released and inventory is
 * exactly as it was before the order.
 */
public class OrderAbortedException extends Exception {
    public OrderAbortedException(String message) {
        super(message);
    }
}
