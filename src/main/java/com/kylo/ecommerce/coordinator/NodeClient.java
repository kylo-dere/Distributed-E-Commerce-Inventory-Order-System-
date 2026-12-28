package com.kylo.ecommerce.coordinator;

import com.kylo.ecommerce.model.OrderItem;
import com.kylo.ecommerce.model.StockSnapshot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Client stub the coordinator uses to talk to one warehouse node. */
public class NodeClient implements WarehouseTransport {

    private static final int TIMEOUT_MS = 5_000;

    private final String host;
    private final int port;

    public NodeClient(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public String endpoint() {
        return host + ":" + port;
    }

    /** @return "warehouseId|location" reported by the node */
    public String ping() throws IOException {
        String response = request("PING");
        String[] parts = response.split("\\|", -1);
        if (parts.length != 3 || !parts[0].equals("OK")) {
            throw new IOException("unexpected response from node at "
                    + endpoint() + ": " + response);
        }
        return parts[1] + "|" + parts[2];
    }

    /** All rows of this node's fragment. */
    public List<StockSnapshot> listStock() throws IOException {
        List<StockSnapshot> result = new ArrayList<>();
        try (Connection conn = connect()) {
            conn.out.println("LIST");
            String line;
            while ((line = conn.in.readLine()) != null && !line.equals("END")) {
                String[] p = line.split("\\|", -1);
                // ITEM|productId|name|priceCents|qty (warehouse id not sent;
                // the coordinator already knows which node it asked)
                result.add(new StockSnapshot("", p[1], p[2],
                        Long.parseLong(p[3]), Integer.parseInt(p[4])));
            }
        }
        return result;
    }

    /** Available quantity of one product at this node. */
    public StockSnapshot query(String productId) throws IOException {
        String[] p = request("QUERY|" + productId).split("\\|", -1);
        return new StockSnapshot(p[1], p[2], p[3],
                Long.parseLong(p[4]), Integer.parseInt(p[5]));
    }

    /**
     * Phase 1 of 2PC.
     *
     * @return {@code null} on a YES vote, otherwise the NO reason
     */
    public String prepare(String transactionId, List<OrderItem> items) throws IOException {
        String encoded = items.stream()
                .map(i -> i.productId() + ":" + i.quantity())
                .collect(Collectors.joining(","));
        String response = request("PREPARE|" + transactionId + "|" + encoded);
        if (response.equals("VOTE|YES")) {
            return null;
        }
        return response.startsWith("VOTE|NO|")
                ? response.substring("VOTE|NO|".length()) : response;
    }

    /** Phase 2: commit. @return false if the node rejected the commit */
    public boolean commit(String transactionId) throws IOException {
        return request("COMMIT|" + transactionId).equals("OK");
    }

    /** Phase 2: abort (release any reservation). */
    public void abort(String transactionId) throws IOException {
        request("ABORT|" + transactionId);
    }

    private String request(String command) throws IOException {
        try (Connection conn = connect()) {
            conn.out.println(command);
            String response = conn.in.readLine();
            if (response == null) {
                throw new IOException("node at " + endpoint() + " closed the connection");
            }
            return response;
        }
    }

    private Connection connect() throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
        socket.setSoTimeout(TIMEOUT_MS);
        return new Connection(socket);
    }

    private static final class Connection implements AutoCloseable {
        final Socket socket;
        final BufferedReader in;
        final PrintWriter out;

        Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
