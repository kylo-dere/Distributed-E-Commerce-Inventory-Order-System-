package com.kylo.ecommerce.node;

import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.StockSnapshot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Exposes a {@link WarehouseNode} over TCP sockets so each warehouse can
 * run as its own process (or even on its own machine). The wire protocol
 * is one pipe-separated command per line:
 *
 * <pre>
 *   PING                                -> OK|&lt;warehouseId&gt;|&lt;location&gt;
 *   LIST                                -> ITEM|&lt;productId&gt;|&lt;name&gt;|&lt;priceCents&gt;|&lt;qty&gt; ... END
 *   QUERY|&lt;productId&gt;                   -> STOCK|&lt;warehouseId&gt;|&lt;productId&gt;|&lt;name&gt;|&lt;priceCents&gt;|&lt;qty&gt;
 *   PREPARE|&lt;txId&gt;|&lt;pid&gt;:&lt;qty&gt;[,...]    -> VOTE|YES  or  VOTE|NO|&lt;reason&gt;
 *   COMMIT|&lt;txId&gt;                       -> OK  or  ERROR|unknown transaction
 *   ABORT|&lt;txId&gt;                        -> OK
 * </pre>
 */
public class WarehouseNodeServer implements AutoCloseable {

    private final WarehouseNode node;
    private final ServerSocket serverSocket;
    private volatile boolean running = true;

    /** @param port TCP port to listen on, or 0 for any free port (tests) */
    public WarehouseNodeServer(WarehouseNode node, int port) throws IOException {
        this.node = node;
        this.serverSocket = new ServerSocket(port);
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public WarehouseNode node() {
        return node;
    }

    /** Accepts connections until {@link #close()} is called. */
    public void serve() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                Thread handler = new Thread(() -> handle(client),
                        node.warehouseId() + "-handler");
                handler.setDaemon(true);
                handler.start();
            } catch (IOException e) {
                if (running) {
                    System.err.println(node.warehouseId() + " accept failed: " + e.getMessage());
                }
            }
        }
    }

    /** Starts {@link #serve()} on a background thread. */
    public Thread startInBackground() {
        Thread thread = new Thread(this::serve, node.warehouseId() + "-server");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    @Override
    public void close() throws IOException {
        running = false;
        serverSocket.close();
    }

    private void handle(Socket client) {
        try (client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(client.getOutputStream(), true,
                     StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (!dispatch(line.trim(), out)) {
                    break;
                }
            }
        } catch (IOException e) {
            System.err.println(node.warehouseId() + " connection error: " + e.getMessage());
        }
    }

    /** @return false when the connection should be closed */
    private boolean dispatch(String line, PrintWriter out) {
        if (line.isEmpty()) {
            return true;
        }
        String[] parts = line.split("\\|", -1);
        switch (parts[0]) {
            case "PING" -> out.println("OK|" + node.warehouseId() + "|" + node.location());
            case "LIST" -> {
                for (StockSnapshot s : node.listStock()) {
                    out.println("ITEM|" + s.productId() + "|" + s.productName()
                            + "|" + s.priceCents() + "|" + s.availableQuantity());
                }
                out.println("END");
            }
            case "QUERY" -> {
                StockSnapshot s = node.query(parts[1]);
                out.println("STOCK|" + s.warehouseId() + "|" + s.productId() + "|"
                        + s.productName() + "|" + s.priceCents() + "|" + s.availableQuantity());
            }
            case "PREPARE" -> {
                String noReason = node.prepare(parts[1], parseItems(parts[2]));
                out.println(noReason == null ? "VOTE|YES" : "VOTE|NO|" + noReason);
            }
            case "COMMIT" -> out.println(node.commit(parts[1])
                    ? "OK" : "ERROR|unknown transaction " + parts[1]);
            case "ABORT" -> {
                node.abort(parts[1]);
                out.println("OK");
            }
            case "BYE" -> {
                return false;
            }
            default -> out.println("ERROR|unknown command " + parts[0]);
        }
        return true;
    }

    private static List<OrderItem> parseItems(String encoded) {
        List<OrderItem> items = new ArrayList<>();
        if (encoded == null || encoded.isBlank()) {
            return items;
        }
        for (String pair : encoded.split(",")) {
            String[] kv = pair.split(":");
            items.add(new OrderItem(kv[0], Integer.parseInt(kv[1])));
        }
        return items;
    }

    /**
     * Runs one warehouse node as its own process.
     * Usage: {@code WarehouseNodeServer <warehouseId> <port>}
     * e.g. {@code WarehouseNodeServer WH-KLA 9101}
     */
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("Usage: WarehouseNodeServer <warehouseId> <port>");
            System.err.println("Known warehouses: WH-KLA (Kampala), WH-NBO (Nairobi), WH-DAR (Dar es Salaam)");
            System.exit(1);
        }
        WarehouseNode node = new WarehouseNode(args[0]);
        try (WarehouseNodeServer server = new WarehouseNodeServer(node, Integer.parseInt(args[1]))) {
            System.out.println(node.warehouseId() + " (" + node.location()
                    + ") listening on port " + server.port());
            server.serve();
        }
    }
}
