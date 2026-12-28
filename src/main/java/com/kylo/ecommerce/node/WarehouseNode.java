package com.kylo.ecommerce.node;

import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.Product;
import com.kylo.ecommerce.model.StockSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One site in the distributed system. It owns exactly one horizontal
 * fragment of INVENTORY and acts as a <em>participant</em> in 2-Phase
 * Commit (Chapter 6):
 *
 * <ul>
 *   <li><b>PREPARE</b> - checks the fragment, reserves the units and votes
 *       YES, or votes NO without changing anything.</li>
 *   <li><b>COMMIT</b> - permanently deducts the reserved units.</li>
 *   <li><b>ABORT</b> - releases the reservation; stock is untouched.</li>
 * </ul>
 *
 * Reserved units are invisible to other transactions, so two concurrent
 * orders can never promise the same unit. All methods are synchronized,
 * making each node's fragment safe under concurrent requests.
 */
public class WarehouseNode {

    private final String warehouseId;
    private final String location;

    /** productId -> row of this fragment (product + quantity on hand). */
    private final Map<String, SeedData.FragmentRow> fragment = new HashMap<>();
    private final Map<String, Integer> onHand = new HashMap<>();

    /** transactionId -> items reserved by a successful PREPARE. */
    private final Map<String, List<OrderItem>> prepared = new HashMap<>();
    /** Transactions already committed, so a repeated COMMIT is harmless. */
    private final Set<String> committed = new HashSet<>();

    public WarehouseNode(String warehouseId) {
        this.warehouseId = warehouseId;
        this.location = SeedData.locationOf(warehouseId);
        SeedData.fragmentFor(warehouseId).forEach((productId, row) -> {
            fragment.put(productId, row);
            onHand.put(productId, row.quantity());
        });
    }

    public String warehouseId() {
        return warehouseId;
    }

    public String location() {
        return location;
    }

    /** Every row of this fragment with its currently available quantity. */
    public synchronized List<StockSnapshot> listStock() {
        List<StockSnapshot> result = new ArrayList<>();
        for (SeedData.FragmentRow row : fragment.values()) {
            result.add(snapshot(row.product()));
        }
        result.sort((a, b) -> a.productId().compareTo(b.productId()));
        return result;
    }

    /** Available quantity of one product in this fragment (0 if absent). */
    public synchronized StockSnapshot query(String productId) {
        SeedData.FragmentRow row = fragment.get(productId);
        if (row == null) {
            return new StockSnapshot(warehouseId, productId, "", 0, 0);
        }
        return snapshot(row.product());
    }

    /**
     * Phase 1 of 2PC. Votes YES and reserves the units if this fragment
     * can supply every item; otherwise votes NO and reserves nothing.
     *
     * @return {@code null} for a YES vote, or the reason for a NO vote
     */
    public synchronized String prepare(String transactionId, List<OrderItem> items) {
        if (prepared.containsKey(transactionId)) {
            return null; // Idempotent: already voted YES for this transaction.
        }
        Map<String, Integer> wanted = new HashMap<>();
        for (OrderItem item : items) {
            wanted.merge(item.productId(), item.quantity(), Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : wanted.entrySet()) {
            int available = availableQuantity(entry.getKey());
            if (available < entry.getValue()) {
                return "insufficient stock of " + entry.getKey() + " at " + warehouseId
                        + " (available " + available + ", requested " + entry.getValue() + ")";
            }
        }
        prepared.put(transactionId, List.copyOf(items));
        return null;
    }

    /**
     * Phase 2 (commit decision). Permanently deducts the reserved units.
     *
     * @return false if the transaction was never prepared here
     */
    public synchronized boolean commit(String transactionId) {
        if (committed.contains(transactionId)) {
            return true; // Idempotent retry of an already-applied commit.
        }
        List<OrderItem> items = prepared.remove(transactionId);
        if (items == null) {
            return false;
        }
        for (OrderItem item : items) {
            onHand.merge(item.productId(), -item.quantity(), Integer::sum);
        }
        committed.add(transactionId);
        return true;
    }

    /** Phase 2 (abort decision). Releases the reservation, if any. */
    public synchronized void abort(String transactionId) {
        prepared.remove(transactionId);
    }

    private StockSnapshot snapshot(Product product) {
        return new StockSnapshot(warehouseId, product.id(), product.name(),
                product.priceCents(), availableQuantity(product.id()));
    }

    /** On hand minus units reserved by prepared (undecided) transactions. */
    private int availableQuantity(String productId) {
        int reserved = 0;
        for (List<OrderItem> items : prepared.values()) {
            for (OrderItem item : items) {
                if (item.productId().equals(productId)) {
                    reserved += item.quantity();
                }
            }
        }
        return onHand.getOrDefault(productId, 0) - reserved;
    }
}
