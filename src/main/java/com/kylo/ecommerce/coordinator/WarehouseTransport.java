package com.kylo.ecommerce.coordinator;

import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.StockSnapshot;

import java.io.IOException;
import java.util.List;

/**
 * How the coordinator talks to one warehouse node. The normal
 * implementation is {@link NodeClient} over TCP sockets, so each
 * warehouse can run as its own process or on its own machine.
 * {@link InProcessNodeClient} calls a node directly in the same JVM,
 * which is useful for tests and for demoing where sockets are blocked;
 * the distributed-query and 2PC logic in the coordinator is identical
 * either way.
 */
public interface WarehouseTransport {

    /** Human-readable address of this node, for error messages. */
    String endpoint();

    /** @return "warehouseId|location" reported by the node */
    String ping() throws IOException;

    /** All rows of this node's fragment. */
    List<StockSnapshot> listStock() throws IOException;

    /** Available quantity of one product at this node. */
    StockSnapshot query(String productId) throws IOException;

    /**
     * Phase 1 of 2PC.
     *
     * @return {@code null} on a YES vote, otherwise the NO reason
     */
    String prepare(String transactionId, List<OrderItem> items) throws IOException;

    /** Phase 2: commit. @return false if the node rejected the commit */
    boolean commit(String transactionId) throws IOException;

    /** Phase 2: abort (release any reservation). */
    void abort(String transactionId) throws IOException;
}
