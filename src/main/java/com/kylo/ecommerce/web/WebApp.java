package com.kylo.ecommerce.web;

import com.kylo.ecommerce.coordinator.InProcessNodeClient;
import com.kylo.ecommerce.coordinator.InsufficientStockException;
import com.kylo.ecommerce.coordinator.NodeClient;
import com.kylo.ecommerce.coordinator.OrderAbortedException;
import com.kylo.ecommerce.coordinator.OrderCoordinator;
import com.kylo.ecommerce.coordinator.WarehouseTransport;
import com.kylo.ecommerce.model.Allocation;
import com.kylo.ecommerce.model.Money;
import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.Receipt;
import com.kylo.ecommerce.node.SeedData;
import com.kylo.ecommerce.node.WarehouseNode;
import com.kylo.ecommerce.node.WarehouseNodeServer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web UI for the Distributed E-Commerce Inventory &amp; Order System.
 *
 * <p>Uses the JDK's built-in HTTP server, so there are still no external
 * dependencies. The browser page (resources/web/index.html) talks to a
 * small JSON API, and every request goes through the same
 * {@link OrderCoordinator} as the console app: catalogue = distributed
 * query across the warehouse fragments, placing an order = 2-Phase
 * Commit across the involved warehouses.
 *
 * <pre>
 *   GET  /                the web page
 *   GET  /api/warehouses  [{"id":"WH-ADD","location":"Addis Ababa"}, ...]
 *   GET  /api/catalog     products with ETB price and stock per warehouse
 *   POST /api/orders      {"customer":"Abdi","items":[{"productId":"P100","quantity":6}]}
 *                         -> receipt JSON, or {"error":"..."} if rejected
 * </pre>
 *
 * Run: {@code java -cp out com.kylo.ecommerce.web.WebApp [--port 8080]
 * [--in-process]} then open http://localhost:8080
 */
public class WebApp {

    private final OrderCoordinator coordinator;
    private final Map<String, String> warehouses;
    private final List<WarehouseTransport> endpoints;
    private final List<String> warehouseIds;

    public WebApp(OrderCoordinator coordinator, List<WarehouseTransport> endpoints,
                  List<String> warehouseIds) throws IOException {
        this.coordinator = coordinator;
        this.endpoints = endpoints;
        this.warehouseIds = warehouseIds;
        this.warehouses = coordinator.discoverWarehouses();
    }

    public static void main(String[] args) throws IOException {
        int port = 8080;
        boolean inProcess = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--port") && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            } else if (args[i].equals("--in-process")) {
                inProcess = true;
            }
        }

        String[] warehouseIds = {SeedData.ADDIS_ABABA, SeedData.DIRE_DAWA, SeedData.HAWASSA};
        List<WarehouseTransport> endpoints = new ArrayList<>();
        List<WarehouseNodeServer> servers = new ArrayList<>();
        for (int i = 0; i < warehouseIds.length; i++) {
            if (inProcess) {
                endpoints.add(new InProcessNodeClient(new WarehouseNode(warehouseIds[i])));
            } else {
                WarehouseNodeServer server =
                        new WarehouseNodeServer(new WarehouseNode(warehouseIds[i]), 9101 + i);
                server.startInBackground();
                servers.add(server);
                endpoints.add(new NodeClient("localhost", server.port()));
            }
            System.out.println("Started " + warehouseIds[i] + " ("
                    + SeedData.locationOf(warehouseIds[i]) + ")"
                    + (inProcess ? " in-process" : " on port " + (9101 + i)));
        }

        WebApp app = new WebApp(new OrderCoordinator(endpoints), endpoints,
                List.of(warehouseIds));
        HttpServer http = HttpServer.create(new InetSocketAddress(port), 0);
        http.createContext("/", app::handlePage);
        http.createContext("/api/warehouses", app::handleWarehouses);
        http.createContext("/api/catalog", app::handleCatalog);
        http.createContext("/api/orders", app::handleOrder);
        http.createContext("/api/health", app::handleHealth);
        http.setExecutor(Executors.newCachedThreadPool());
        http.start();
        System.out.println("Web UI running at http://localhost:" + port);
        System.out.println("Press Ctrl+C to stop.");
    }

    // ---- HTTP handlers -------------------------------------------------

    private void handlePage(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getPath().equals("/")) {
            send(exchange, 404, "text/plain", "Not found");
            return;
        }
        try (InputStream in = WebApp.class.getResourceAsStream("/web/index.html")) {
            if (in == null) {
                send(exchange, 404, "text/plain",
                        "index.html not found on classpath - did you run build.sh / build.bat?");
                return;
            }
            send(exchange, 200, "text/html; charset=utf-8",
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private void handleWarehouses(HttpExchange exchange) throws IOException {
        StringBuilder json = new StringBuilder("[");
        boolean first = true;
        for (Map.Entry<String, String> entry : warehouses.entrySet()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"id\":\"").append(escape(entry.getKey()))
                    .append("\",\"location\":\"").append(escape(entry.getValue()))
                    .append("\"}");
        }
        send(exchange, 200, "application/json", json.append(']').toString());
    }

    /**
     * Pings every warehouse server so each one can be checked on its own:
     * [{"id":"WH-ADD","location":"Addis Ababa","endpoint":"localhost:9101",
     *   "status":"online","responseMs":2}, ...]
     */
    private void handleHealth(HttpExchange exchange) throws IOException {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < endpoints.size(); i++) {
            WarehouseTransport endpoint = endpoints.get(i);
            String warehouseId = warehouseIds.get(i);
            if (i > 0) {
                json.append(',');
            }
            long start = System.nanoTime();
            String status;
            String detail;
            try {
                detail = endpoint.ping();
                status = "online";
            } catch (IOException e) {
                status = "offline";
                detail = e.getMessage();
            }
            long responseMs = (System.nanoTime() - start) / 1_000_000;
            json.append("{\"id\":\"").append(escape(warehouseId))
                    .append("\",\"location\":\"")
                    .append(escape(warehouses.getOrDefault(warehouseId,
                            SeedData.locationOf(warehouseId))))
                    .append("\",\"endpoint\":\"").append(escape(endpoint.endpoint()))
                    .append("\",\"status\":\"").append(status)
                    .append("\",\"responseMs\":").append(responseMs)
                    .append(",\"detail\":\"").append(escape(detail))
                    .append("\"}");
        }
        send(exchange, 200, "application/json", json.append(']').toString());
    }

    private void handleCatalog(HttpExchange exchange) throws IOException {
        try {
            StringBuilder json = new StringBuilder("[");
            boolean first = true;
            for (OrderCoordinator.CatalogEntry entry : coordinator.listCatalog()) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append("{\"productId\":\"").append(escape(entry.productId()))
                        .append("\",\"name\":\"").append(escape(entry.productName()))
                        .append("\",\"price\":\"").append(escape(Money.format(entry.priceCents())))
                        .append("\",\"priceCents\":").append(entry.priceCents())
                        .append(",\"totalAvailable\":").append(entry.totalAvailable())
                        .append(",\"byWarehouse\":{");
                boolean firstWarehouse = true;
                for (String warehouseId : warehouses.keySet()) {
                    if (!firstWarehouse) {
                        json.append(',');
                    }
                    firstWarehouse = false;
                    json.append('"').append(escape(warehouseId)).append("\":")
                            .append(entry.byWarehouse().getOrDefault(warehouseId, 0));
                }
                json.append("}}");
            }
            send(exchange, 200, "application/json", json.append(']').toString());
        } catch (IOException e) {
            sendError(exchange, 502, "Could not query warehouses: " + e.getMessage());
        }
    }

    private void handleOrder(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equalsIgnoreCase("POST")) {
            sendError(exchange, 405, "Use POST to place an order");
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8);
        String customer = parseCustomer(body);
        List<OrderItem> items = parseItems(body);
        if (customer.isBlank()) {
            sendError(exchange, 400, "Please enter a customer name");
            return;
        }
        if (items.isEmpty()) {
            sendError(exchange, 400, "Choose a quantity for at least one product");
            return;
        }
        try {
            Receipt receipt = coordinator.placeOrder(customer, items);
            saveReceipt(receipt);
            send(exchange, 200, "application/json", receiptJson(receipt));
        } catch (InsufficientStockException | OrderAbortedException
                 | IllegalArgumentException e) {
            sendError(exchange, 400, e.getMessage());
        } catch (IOException e) {
            sendError(exchange, 502, "Order failed: " + e.getMessage());
        }
    }

    // ---- JSON helpers (small and dependency-free) ----------------------

    private String receiptJson(Receipt receipt) {
        StringBuilder json = new StringBuilder();
        json.append("{\"orderId\":\"").append(escape(receipt.orderId()))
                .append("\",\"transactionId\":\"").append(escape(receipt.transactionId()))
                .append("\",\"customer\":\"").append(escape(receipt.customerName()))
                .append("\",\"total\":\"").append(escape(Money.format(receipt.totalCents())))
                .append("\",\"lines\":[");
        boolean first = true;
        for (Receipt.Line line : receipt.lines()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"productId\":\"").append(escape(line.productId()))
                    .append("\",\"name\":\"").append(escape(line.productName()))
                    .append("\",\"quantity\":").append(line.quantity())
                    .append(",\"unitPrice\":\"").append(escape(Money.format(line.unitPriceCents())))
                    .append("\",\"lineTotal\":\"").append(escape(Money.format(line.lineTotalCents())))
                    .append("\"}");
        }
        json.append("],\"allocations\":[");
        first = true;
        for (Allocation allocation : receipt.allocations()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"warehouseId\":\"").append(escape(allocation.warehouseId()))
                    .append("\",\"location\":\"")
                    .append(escape(warehouses.getOrDefault(allocation.warehouseId(), "")))
                    .append("\",\"productId\":\"").append(escape(allocation.productId()))
                    .append("\",\"quantity\":").append(allocation.quantity())
                    .append('}');
        }
        json.append("],\"receiptText\":\"").append(escape(receipt.format())).append("\"}");
        return json.toString();
    }

    private static final Pattern CUSTOMER_PATTERN =
            Pattern.compile("\"customer\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern ITEM_PATTERN = Pattern.compile(
            "\"productId\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"quantity\"\\s*:\\s*(\\d+)");

    private static String parseCustomer(String body) {
        Matcher matcher = CUSTOMER_PATTERN.matcher(body);
        if (!matcher.find()) {
            return "";
        }
        return matcher.group(1).replace("\\\"", "\"").replace("\\\\", "\\").trim();
    }

    private static List<OrderItem> parseItems(String body) {
        List<OrderItem> items = new ArrayList<>();
        Matcher matcher = ITEM_PATTERN.matcher(body);
        while (matcher.find()) {
            int quantity = Integer.parseInt(matcher.group(2));
            if (quantity > 0) {
                items.add(new OrderItem(matcher.group(1), quantity));
            }
        }
        return items;
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static void saveReceipt(Receipt receipt) {
        try {
            Path dir = Path.of("receipts");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(receipt.orderId() + ".txt"), receipt.format());
        } catch (IOException ignored) {
            // The receipt is still returned to the browser.
        }
    }

    private static void sendError(HttpExchange exchange, int status, String message)
            throws IOException {
        send(exchange, status, "application/json",
                "{\"error\":\"" + escape(message) + "\"}");
    }

    private static void send(HttpExchange exchange, int status, String contentType,
                             String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
