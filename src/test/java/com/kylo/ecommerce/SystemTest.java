package com.kylo.ecommerce;

import com.kylo.ecommerce.coordinator.InsufficientStockException;
import com.kylo.ecommerce.coordinator.InProcessNodeClient;
import com.kylo.ecommerce.coordinator.WarehouseTransport;
import com.kylo.ecommerce.coordinator.OrderCoordinator;
import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.Receipt;
import com.kylo.ecommerce.node.SeedData;
import com.kylo.ecommerce.node.WarehouseNode;

import java.util.List;

/**
 * Integration tests with no test-framework dependency: drives the three
 * warehouse nodes through the coordinator (in-process transport, so the
 * tests run anywhere; the socket transport shares the same coordinator
 * and 2PC logic). Run with ./test.sh - exits non-zero on any failure.
 */
public class SystemTest {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        List<WarehouseTransport> endpoints = List.of(
                new InProcessNodeClient(new WarehouseNode(SeedData.ADDIS_ABABA)),
                new InProcessNodeClient(new WarehouseNode(SeedData.DIRE_DAWA)),
                new InProcessNodeClient(new WarehouseNode(SeedData.HAWASSA)));
        {
            OrderCoordinator coordinator = new OrderCoordinator(endpoints);
            coordinator.discoverWarehouses();

            testDistributedQueryMergesFragments(coordinator);
            testCrossWarehouseOrderCommits(coordinator);
            testOversellChangesNothing(coordinator);
            testPrepareNoVoteAndAbortRelease(endpoints.get(0));

            System.out.println("\nALL TESTS PASSED (" + passed + " checks)");
        }
    }

    private static void testDistributedQueryMergesFragments(OrderCoordinator coordinator)
            throws Exception {
        var catalog = coordinator.listCatalog();
        check(catalog.size() == 6, "catalogue merges fragments into 6 products");
        var laptop = catalog.stream()
                .filter(e -> e.productId().equals("P100")).findFirst().orElseThrow();
        check(laptop.totalAvailable() == 8, "laptop total = 5 (ADD) + 3 (DIR) = 8");
        check(laptop.byWarehouse().get(SeedData.ADDIS_ABABA) == 5, "Addis Ababa fragment holds 5 laptops");
        check(laptop.byWarehouse().get(SeedData.DIRE_DAWA) == 3, "Dire Dawa fragment holds 3 laptops");
    }

    private static void testCrossWarehouseOrderCommits(OrderCoordinator coordinator)
            throws Exception {
        Receipt receipt = coordinator.placeOrder("Test Customer", List.of(
                new OrderItem("P100", 6),
                new OrderItem("P103", 10)));
        check(receipt.allocations().stream()
                        .filter(a -> a.productId().equals("P100")).count() == 2,
                "6 laptops allocated across 2 warehouses");
        check(receipt.totalCents() == 6 * 14_500_000L + 10 * 450_000L,
                "receipt total is correct (ETB 915,000.00)");
        check(receipt.format().contains("COMMITTED"), "receipt shows COMMITTED status");

        var laptop = coordinator.listCatalog().stream()
                .filter(e -> e.productId().equals("P100")).findFirst().orElseThrow();
        check(laptop.totalAvailable() == 2, "laptop stock drops 8 -> 2 after commit");
    }

    private static void testOversellChangesNothing(OrderCoordinator coordinator)
            throws Exception {
        int phonesBefore = totalAvailable(coordinator, "P101");
        boolean rejected = false;
        try {
            coordinator.placeOrder("Test Customer", List.of(new OrderItem("P101", 500)));
        } catch (InsufficientStockException expected) {
            rejected = true;
        }
        check(rejected, "oversell order is rejected");
        check(totalAvailable(coordinator, "P101") == phonesBefore,
                "phone stock unchanged after rejected order");
    }

    private static void testPrepareNoVoteAndAbortRelease(WarehouseTransport addisAbaba) throws Exception {
        // Addis Ababa has 12 smartphones. Preparing 20 must vote NO.
        String noReason = addisAbaba.prepare("TX-TEST-NO", List.of(new OrderItem("P101", 20)));
        check(noReason != null, "PREPARE beyond fragment stock votes NO");

        // Preparing 12 votes YES and reserves them; ABORT releases them.
        String yes = addisAbaba.prepare("TX-TEST-ABORT", List.of(new OrderItem("P101", 12)));
        check(yes == null, "PREPARE within fragment stock votes YES");
        check(addisAbaba.query("P101").availableQuantity() == 0,
                "prepared units are reserved (unavailable to others)");
        addisAbaba.abort("TX-TEST-ABORT");
        check(addisAbaba.query("P101").availableQuantity() == 12,
                "ABORT releases the reservation");
    }

    private static int totalAvailable(OrderCoordinator coordinator, String productId)
            throws Exception {
        return coordinator.listCatalog().stream()
                .filter(e -> e.productId().equals(productId))
                .findFirst().orElseThrow().totalAvailable();
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("  ok - " + label);
    }
}
