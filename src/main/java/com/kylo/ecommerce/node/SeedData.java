package com.kylo.ecommerce.node;

import com.kylo.ecommerce.model.Product;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Horizontal fragmentation of the global INVENTORY relation (Chapter 3).
 *
 * <p>The global relation is
 * {@code INVENTORY(product_id, warehouse_id, quantity)}. It is fragmented
 * by the predicate {@code warehouse_id = <site>}, so each warehouse node
 * stores only its own fragment:
 *
 * <pre>
 *   INVENTORY_ADD = sigma[warehouse_id='WH-ADD'](INVENTORY)  -- Addis Ababa
 *   INVENTORY_DIR = sigma[warehouse_id='WH-DIR'](INVENTORY)  -- Dire Dawa
 *   INVENTORY_HAW = sigma[warehouse_id='WH-HAW'](INVENTORY)  -- Hawassa
 * </pre>
 *
 * The fragments are disjoint and their union reconstructs the global
 * relation. The same product may appear in several fragments with
 * different quantities, which is why checking stock for an order is a
 * distributed query across all nodes.
 */
public final class SeedData {

    /** One row of a fragment: a product and the quantity held at this site. */
    public record FragmentRow(Product product, int quantity) {
    }

    public static final String ADDIS_ABABA = "WH-ADD";
    public static final String DIRE_DAWA = "WH-DIR";
    public static final String HAWASSA = "WH-HAW";

    private static final Product LAPTOP = new Product("P100", "Laptop", 14_500_000);  // ETB 145,000.00
    private static final Product PHONE = new Product("P101", "Smartphone", 6_500_000);  // ETB 65,000.00
    private static final Product HEADPHONES = new Product("P102", "Headphones", 850_000);  // ETB 8,500.00
    private static final Product KEYBOARD = new Product("P103", "Keyboard", 450_000);  // ETB 4,500.00
    private static final Product MONITOR = new Product("P104", "Monitor", 3_800_000);  // ETB 38,000.00
    private static final Product MOUSE = new Product("P105", "Mouse", 250_000);  // ETB 2,500.00

    private SeedData() {
    }

    /** Returns the inventory fragment owned by the given warehouse. */
    public static Map<String, FragmentRow> fragmentFor(String warehouseId) {
        Map<String, FragmentRow> fragment = new LinkedHashMap<>();
        switch (warehouseId) {
            case ADDIS_ABABA -> {
                put(fragment, LAPTOP, 5);
                put(fragment, PHONE, 12);
                put(fragment, HEADPHONES, 20);
                put(fragment, KEYBOARD, 8);
            }
            case DIRE_DAWA -> {
                put(fragment, LAPTOP, 3);
                put(fragment, PHONE, 6);
                put(fragment, HEADPHONES, 10);
                put(fragment, MONITOR, 7);
            }
            case HAWASSA -> {
                put(fragment, PHONE, 4);
                put(fragment, KEYBOARD, 15);
                put(fragment, MONITOR, 2);
                put(fragment, MOUSE, 25);
            }
            default -> {
                // Unknown warehouse: starts with an empty fragment.
            }
        }
        return fragment;
    }

    /** Human-readable location for a warehouse id. */
    public static String locationOf(String warehouseId) {
        return switch (warehouseId) {
            case ADDIS_ABABA -> "Addis Ababa";
            case DIRE_DAWA -> "Dire Dawa";
            case HAWASSA -> "Hawassa";
            default -> warehouseId;
        };
    }

    private static void put(Map<String, FragmentRow> fragment, Product product, int quantity) {
        fragment.put(product.id(), new FragmentRow(product, quantity));
    }
}
