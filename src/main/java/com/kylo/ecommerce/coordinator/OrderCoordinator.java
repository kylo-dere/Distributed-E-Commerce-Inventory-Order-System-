package com.kylo.ecommerce.coordinator;

import com.kylo.ecommerce.model.Allocation;
import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.Receipt;
import com.kylo.ecommerce.model.StockSnapshot;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The coordinator site. It owns no inventory itself; instead it:
 *
 * <ol>
 *   <li><b>Distributed query processing (Chapter 4)</b> - a stock check is
 *       decomposed into one sub-query per fragment, sent to all warehouse
 *       nodes in parallel (scatter), and the partial answers are merged
 *       (gather) into global availability.</li>
 *   <li><b>Allocation</b> - decides which warehouse supplies how many
 *       units, preferring the fragment with the most stock so an order
 *       touches as few sites as possible.</li>
 *   <li><b>Distributed transaction / 2-Phase Commit (Chapter 6)</b> -
 *       PREPARE on every involved node; if all vote YES, COMMIT
 *       everywhere and issue a receipt; if any votes NO (or is
 *       unreachable), ABORT everywhere so the order is atomic across
 *       sites: it happens at all warehouses or at none.</li>
 * </ol>
 */
public class OrderCoordinator {

    /** One product in the merged global catalogue. */
    public record CatalogEntry(String productId, String productName, long priceCents,
                               int totalAvailable, Map<String, Integer> byWarehouse) {
    }

    private final List<WarehouseTransport> nodes;
    private final Map<WarehouseTransport, String> warehouseIds = new LinkedHashMap<>();

    public OrderCoordinator(List<WarehouseTransport> nodes) {
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("at least one warehouse node is required");
        }
        this.nodes = List.copyOf(nodes);
    }

    /** Pings every node and remembers which warehouse each endpoint is. */
    public Map<String, String> discoverWarehouses() throws IOException {
        Map<String, String> found = new LinkedHashMap<>();
        for (WarehouseTransport node : nodes) {
            String[] parts = node.ping().split("\\|", -1);
            warehouseIds.put(node, parts[0]);
            found.put(parts[0], parts[1]);
        }
        return found;
    }

    /**
     * Distributed query: LIST is sent to every fragment in parallel and
     * the partial results are merged by product (a distributed
     * GROUP BY product_id with SUM(quantity)).
     */
    public List<CatalogEntry> listCatalog() throws IOException {
        Map<WarehouseTransport, List<StockSnapshot>> partials = scatter(node -> node.listStock());
        Map<String, CatalogEntry> merged = new LinkedHashMap<>();
        for (Map.Entry<WarehouseTransport, List<StockSnapshot>> entry : partials.entrySet()) {
            String warehouseId = warehouseIdOf(entry.getKey());
            for (StockSnapshot s : entry.getValue()) {
                merged.merge(s.productId(),
                        new CatalogEntry(s.productId(), s.productName(), s.priceCents(),
                                s.availableQuantity(),
                                new LinkedHashMap<>(Map.of(warehouseId, s.availableQuantity()))),
                        (existing, added) -> {
                            Map<String, Integer> byWarehouse =
                                    new LinkedHashMap<>(existing.byWarehouse());
                            byWarehouse.putAll(added.byWarehouse());
                            return new CatalogEntry(existing.productId(), existing.productName(),
                                    existing.priceCents(),
                                    existing.totalAvailable() + added.totalAvailable(),
                                    byWarehouse);
                        });
            }
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(CatalogEntry::productId))
                .toList();
    }

    /**
     * Places an order as one distributed transaction.
     *
     * @return the receipt, issued only after a successful COMMIT everywhere
     * @throws InsufficientStockException if all fragments together lack stock
     * @throws OrderAbortedException      if 2PC aborts (NO vote / node down)
     */
    public Receipt placeOrder(String customerName, List<OrderItem> items)
            throws InsufficientStockException, OrderAbortedException, IOException {
        if (items.isEmpty()) {
            throw new IllegalArgumentException("order must contain at least one item");
        }
        // Merge duplicate product lines into one line per product.
        Map<String, Integer> wanted = new LinkedHashMap<>();
        for (OrderItem item : items) {
            wanted.merge(item.productId(), item.quantity(), Integer::sum);
        }

        // ---- Distributed query: ask every fragment about every product.
        Map<String, List<StockSnapshot>> stockByProduct = new LinkedHashMap<>();
        Map<String, StockSnapshot> productInfo = new LinkedHashMap<>();
        for (String productId : wanted.keySet()) {
            Map<WarehouseTransport, StockSnapshot> partials =
                    scatter(node -> node.query(productId));
            List<StockSnapshot> snapshots = new ArrayList<>(partials.values());
            stockByProduct.put(productId, snapshots);
            snapshots.stream()
                    .filter(s -> !s.productName().isEmpty())
                    .findFirst()
                    .ifPresent(s -> productInfo.put(productId, s));
        }

        // ---- Allocation: largest fragment first, fewest sites involved.
        List<Allocation> allocations = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : wanted.entrySet()) {
            String productId = entry.getKey();
            int remaining = entry.getValue();
            List<StockSnapshot> candidates = new ArrayList<>(stockByProduct.get(productId));
            candidates.sort(Comparator.comparingInt(StockSnapshot::availableQuantity).reversed());
            int totalAvailable = candidates.stream()
                    .mapToInt(StockSnapshot::availableQuantity).sum();
            if (totalAvailable < remaining) {
                throw new InsufficientStockException(
                        "only " + totalAvailable + " unit(s) of " + productId
                                + " available across all warehouses, but "
                                + remaining + " were requested");
            }
            for (StockSnapshot candidate : candidates) {
                if (remaining == 0) {
                    break;
                }
                int take = Math.min(remaining, candidate.availableQuantity());
                if (take > 0) {
                    allocations.add(new Allocation(candidate.warehouseId(), productId, take));
                    remaining -= take;
                }
            }
        }

        // Group allocations per warehouse: each participant prepares once.
        Map<String, List<OrderItem>> itemsByWarehouse = new LinkedHashMap<>();
        for (Allocation allocation : allocations) {
            itemsByWarehouse.computeIfAbsent(allocation.warehouseId(), k -> new ArrayList<>())
                    .add(new OrderItem(allocation.productId(), allocation.quantity()));
        }

        String transactionId = "TX-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        List<WarehouseTransport> preparedNodes = new ArrayList<>();

        // ---- 2PC Phase 1: PREPARE (vote). Any NO / failure aborts all.
        for (Map.Entry<String, List<OrderItem>> entry : itemsByWarehouse.entrySet()) {
            WarehouseTransport node = nodeForWarehouse(entry.getKey());
            try {
                String noReason = node.prepare(transactionId, entry.getValue());
                if (noReason != null) {
                    abortAll(transactionId, preparedNodes);
                    throw new OrderAbortedException(
                            "warehouse " + entry.getKey() + " voted NO: " + noReason);
                }
                preparedNodes.add(node);
            } catch (IOException e) {
                abortAll(transactionId, preparedNodes);
                throw new OrderAbortedException(
                        "warehouse " + entry.getKey() + " unreachable during PREPARE ("
                                + e.getMessage() + "); transaction aborted");
            }
        }

        // ---- 2PC Phase 2: all voted YES, so the decision is COMMIT.
        // The decision is final: a node that misses COMMIT is retried,
        // because it has already promised (by voting YES) that it can commit.
        for (WarehouseTransport node : preparedNodes) {
            commitWithRetry(node, transactionId);
        }

        // ---- Receipt.
        List<Receipt.Line> lines = new ArrayList<>();
        long totalCents = 0;
        for (Map.Entry<String, Integer> entry : wanted.entrySet()) {
            StockSnapshot info = productInfo.get(entry.getKey());
            Receipt.Line line = new Receipt.Line(entry.getKey(), info.productName(),
                    entry.getValue(), info.priceCents());
            lines.add(line);
            totalCents += line.lineTotalCents();
        }
        String orderId = "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return new Receipt(orderId, transactionId, customerName, Instant.now(),
                lines, allocations, totalCents);
    }

    /** Sends one sub-query to all nodes in parallel and gathers the answers. */
    private <T> Map<WarehouseTransport, T> scatter(NodeQuery<T> query) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(nodes.size());
        try {
            Map<WarehouseTransport, CompletableFuture<T>> futures = new LinkedHashMap<>();
            for (WarehouseTransport node : nodes) {
                futures.put(node, CompletableFuture.supplyAsync(() -> {
                    try {
                        return query.run(node);
                    } catch (IOException e) {
                        throw new NodeQueryException(node.endpoint(), e);
                    }
                }, pool));
            }
            Map<WarehouseTransport, T> results = new LinkedHashMap<>();
            for (Map.Entry<WarehouseTransport, CompletableFuture<T>> entry : futures.entrySet()) {
                try {
                    results.put(entry.getKey(), entry.getValue().join());
                } catch (RuntimeException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    throw new IOException("distributed query failed: " + cause.getMessage(),
                            cause);
                }
            }
            return results;
        } finally {
            pool.shutdown();
        }
    }

    private void abortAll(String transactionId, List<WarehouseTransport> preparedNodes) {
        for (WarehouseTransport node : preparedNodes) {
            try {
                node.abort(transactionId);
            } catch (IOException ignored) {
                // Best effort: the reservation also dies with the node,
                // and aborting is idempotent, so a later retry is safe.
            }
        }
    }

    private void commitWithRetry(WarehouseTransport node, String transactionId) throws IOException {
        IOException lastFailure = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                if (node.commit(transactionId)) {
                    return;
                }
                lastFailure = new IOException("node rejected COMMIT for " + transactionId);
            } catch (IOException e) {
                lastFailure = e;
            }
        }
        // In a production system the coordinator would persist the COMMIT
        // decision in its log and keep retrying during recovery; here we
        // surface the failure loudly instead of pretending success.
        throw new IOException("COMMIT decision recorded for " + transactionId
                + " but node " + node.endpoint() + " could not be reached to apply it",
                lastFailure);
    }

    private String warehouseIdOf(WarehouseTransport node) throws IOException {
        String id = warehouseIds.get(node);
        if (id == null) {
            discoverWarehouses();
            id = warehouseIds.get(node);
        }
        return id;
    }

    private WarehouseTransport nodeForWarehouse(String warehouseId) throws IOException {
        for (WarehouseTransport node : nodes) {
            if (warehouseId.equals(warehouseIdOf(node))) {
                return node;
            }
        }
        throw new IOException("no node endpoint known for warehouse " + warehouseId);
    }

    @FunctionalInterface
    private interface NodeQuery<T> {
        T run(WarehouseTransport node) throws IOException;
    }

    private static final class NodeQueryException extends RuntimeException {
        NodeQueryException(String endpoint, IOException cause) {
            super("node at " + endpoint + " failed: " + cause.getMessage(), cause);
        }
    }
}
