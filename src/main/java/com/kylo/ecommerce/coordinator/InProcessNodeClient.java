package com.kylo.ecommerce.coordinator;

import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.StockSnapshot;
import com.kylo.ecommerce.node.WarehouseNode;

import java.util.List;

/**
 * Talks to a {@link WarehouseNode} directly in the same JVM instead of
 * over a socket. Used by the integration tests and by
 * {@code Main --in-process}; the coordinator's distributed query and
 * 2-Phase Commit behaviour is exactly the same as with socket nodes.
 */
public class InProcessNodeClient implements WarehouseTransport {

    private final WarehouseNode node;

    public InProcessNodeClient(WarehouseNode node) {
        this.node = node;
    }

    @Override
    public String endpoint() {
        return "in-process:" + node.warehouseId();
    }

    @Override
    public String ping() {
        return node.warehouseId() + "|" + node.location();
    }

    @Override
    public List<StockSnapshot> listStock() {
        return node.listStock();
    }

    @Override
    public StockSnapshot query(String productId) {
        return node.query(productId);
    }

    @Override
    public String prepare(String transactionId, List<OrderItem> items) {
        return node.prepare(transactionId, items);
    }

    @Override
    public boolean commit(String transactionId) {
        return node.commit(transactionId);
    }

    @Override
    public void abort(String transactionId) {
        node.abort(transactionId);
    }
}
