package com.kylo.ecommerce.app;

import com.kylo.ecommerce.coordinator.InsufficientStockException;
import com.kylo.ecommerce.coordinator.InProcessNodeClient;
import com.kylo.ecommerce.coordinator.NodeClient;
import com.kylo.ecommerce.coordinator.WarehouseTransport;
import com.kylo.ecommerce.coordinator.OrderAbortedException;
import com.kylo.ecommerce.coordinator.OrderCoordinator;
import com.kylo.ecommerce.model.Money;
import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.Receipt;
import com.kylo.ecommerce.node.SeedData;
import com.kylo.ecommerce.node.WarehouseNode;
import com.kylo.ecommerce.node.WarehouseNodeServer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

/**
 * Entry point.
 *
 * <pre>
 *   java -cp out com.kylo.ecommerce.app.Main            interactive menu
 *   java -cp out com.kylo.ecommerce.app.Main --demo     scripted demo, then exit
 *   java -cp out com.kylo.ecommerce.app.Main --in-process
 *                                                       nodes in this JVM
 *                                                       instead of sockets
 *                                                       (combine with --demo)
 *   java -cp out com.kylo.ecommerce.app.Main --nodes host:port,host:port,...
 *                                                       connect to warehouse
 *                                                       nodes started separately
 * </pre>
 *
 * Without {@code --nodes}, the three warehouse nodes (Addis Ababa, Dire Dawa,
 * Hawassa) are started in this process on ports 9101-9103, each
 * still communicating over real TCP sockets.
 */
public class Main {

    public static void main(String[] args) throws IOException {
        boolean demo = false;
        List<WarehouseTransport> endpoints = null;
        boolean inProcess = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--demo")) {
                demo = true;
            } else if (args[i].equals("--in-process")) {
                inProcess = true;
            } else if (args[i].equals("--nodes") && i + 1 < args.length) {
                endpoints = parseEndpoints(args[++i]);
            }
        }

        List<WarehouseNodeServer> localServers = new ArrayList<>();
        if (endpoints == null && inProcess) {
            endpoints = startInProcessNodes();
        } else if (endpoints == null) {
            endpoints = startLocalNodes(localServers);
        }

        try {
            OrderCoordinator coordinator = new OrderCoordinator(endpoints);
            System.out.println("Connected warehouses: " + coordinator.discoverWarehouses());
            if (demo) {
                runDemo(coordinator);
            } else {
                runMenu(coordinator);
            }
        } finally {
            for (WarehouseNodeServer server : localServers) {
                server.close();
            }
        }
    }

    private static List<WarehouseTransport> startLocalNodes(List<WarehouseNodeServer> servers)
            throws IOException {
        String[] warehouseIds = {SeedData.ADDIS_ABABA, SeedData.DIRE_DAWA, SeedData.HAWASSA};
        List<WarehouseTransport> endpoints = new ArrayList<>();
        for (int i = 0; i < warehouseIds.length; i++) {
            WarehouseNodeServer server =
                    new WarehouseNodeServer(new WarehouseNode(warehouseIds[i]), 9101 + i);
            server.startInBackground();
            servers.add(server);
            endpoints.add(new NodeClient("localhost", server.port()));
            System.out.println("Started " + warehouseIds[i] + " ("
                    + SeedData.locationOf(warehouseIds[i]) + ") on port " + server.port());
        }
        return endpoints;
    }

    private static List<WarehouseTransport> startInProcessNodes() {
        String[] warehouseIds = {SeedData.ADDIS_ABABA, SeedData.DIRE_DAWA, SeedData.HAWASSA};
        List<WarehouseTransport> endpoints = new ArrayList<>();
        for (String warehouseId : warehouseIds) {
            endpoints.add(new InProcessNodeClient(new WarehouseNode(warehouseId)));
            System.out.println("Started " + warehouseId + " ("
                    + SeedData.locationOf(warehouseId) + ") in-process");
        }
        return endpoints;
    }

    private static List<WarehouseTransport> parseEndpoints(String csv) {
        List<WarehouseTransport> endpoints = new ArrayList<>();
        for (String part : csv.split(",")) {
            String[] hostPort = part.trim().split(":");
            endpoints.add(new NodeClient(hostPort[0], Integer.parseInt(hostPort[1])));
        }
        return endpoints;
    }

    /** Scripted end-to-end demonstration of all three DDBMS concepts. */
    private static void runDemo(OrderCoordinator coordinator) throws IOException {
        System.out.println("\n=== 1. Distributed query: global catalogue ===");
        printCatalog(coordinator);

        System.out.println("\n=== 2. Order spanning warehouses (2-Phase Commit) ===");
        System.out.println("Ordering 6 laptops (Addis Ababa has 5, Dire Dawa has 3)"
                + " and 10 keyboards...");
        try {
            Receipt receipt = coordinator.placeOrder("Abdi", List.of(
                    new OrderItem("P100", 6),
                    new OrderItem("P103", 10)));
            System.out.println(receipt.format());
            saveReceipt(receipt);
        } catch (InsufficientStockException | OrderAbortedException e) {
            System.out.println("Order failed: " + e.getMessage());
        }

        System.out.println("=== 3. Catalogue after the committed order ===");
        printCatalog(coordinator);

        System.out.println("\n=== 4. Oversell attempt (must change nothing) ===");
        try {
            coordinator.placeOrder("Abdi", List.of(new OrderItem("P101", 500)));
            System.out.println("ERROR: oversell unexpectedly succeeded");
        } catch (InsufficientStockException | OrderAbortedException e) {
            System.out.println("Order correctly rejected: " + e.getMessage());
        }
        printCatalog(coordinator);
    }

    private static void runMenu(OrderCoordinator coordinator) throws IOException {
        Scanner scanner = new Scanner(System.in);
        while (true) {
            System.out.println("""
                    
                    ===== Distributed E-Commerce Inventory & Order System =====
                    1. View global catalogue (distributed query)
                    2. Place an order (2-Phase Commit)
                    0. Exit
                    Choose:""");
            String choice = scanner.nextLine().trim();
            switch (choice) {
                case "1" -> printCatalog(coordinator);
                case "2" -> placeOrderInteractive(coordinator, scanner);
                case "0" -> {
                    System.out.println("Goodbye.");
                    return;
                }
                default -> System.out.println("Unknown choice: " + choice);
            }
        }
    }

    private static void placeOrderInteractive(OrderCoordinator coordinator, Scanner scanner)
            throws IOException {
        System.out.print("Customer name: ");
        String customer = scanner.nextLine().trim();
        List<OrderItem> items = new ArrayList<>();
        while (true) {
            System.out.print("Product ID (blank to finish): ");
            String productId = scanner.nextLine().trim().toUpperCase();
            if (productId.isEmpty()) {
                break;
            }
            System.out.print("Quantity: ");
            int quantity = Integer.parseInt(scanner.nextLine().trim());
            items.add(new OrderItem(productId, quantity));
        }
        if (items.isEmpty()) {
            System.out.println("No items entered; order cancelled.");
            return;
        }
        try {
            Receipt receipt = coordinator.placeOrder(customer, items);
            System.out.println(receipt.format());
            saveReceipt(receipt);
        } catch (InsufficientStockException | OrderAbortedException e) {
            System.out.println("Order not placed: " + e.getMessage());
        }
    }

    private static void printCatalog(OrderCoordinator coordinator) throws IOException {
        System.out.printf("%-6s %-14s %10s %8s   %s%n",
                "ID", "Product", "Price", "Total", "By warehouse");
        for (OrderCoordinator.CatalogEntry entry : coordinator.listCatalog()) {
            System.out.printf("%-6s %-14s %10s %8d   %s%n",
                    entry.productId(), entry.productName(),
                    Money.format(entry.priceCents()), entry.totalAvailable(),
                    entry.byWarehouse());
        }
    }

    private static void saveReceipt(Receipt receipt) throws IOException {
        Path dir = Path.of("receipts");
        Files.createDirectories(dir);
        Path file = dir.resolve(receipt.orderId() + ".txt");
        Files.writeString(file, receipt.format());
        System.out.println("Receipt saved to " + file);
    }
}
