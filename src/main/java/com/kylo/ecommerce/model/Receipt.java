package com.kylo.ecommerce.model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Proof of a committed order. A receipt is only generated after every
 * participating warehouse has voted YES in phase 1 of 2PC and the
 * coordinator has issued COMMIT in phase 2.
 */
public record Receipt(String orderId, String transactionId, String customerName,
                      Instant issuedAt, List<Line> lines,
                      List<Allocation> allocations, long totalCents) {

    /** One purchased product line on the receipt. */
    public record Line(String productId, String productName, int quantity,
                       long unitPriceCents) {
        public long lineTotalCents() {
            return unitPriceCents * quantity;
        }
    }

    /** Renders the receipt as plain text for the console / a .txt file. */
    public String format() {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneId.systemDefault());
        StringBuilder sb = new StringBuilder();
        sb.append("==================================================\n");
        sb.append("        DISTRIBUTED E-COMMERCE RECEIPT\n");
        sb.append("==================================================\n");
        sb.append("Order ID       : ").append(orderId).append('\n');
        sb.append("Transaction ID : ").append(transactionId).append('\n');
        sb.append("Customer       : ").append(customerName).append('\n');
        sb.append("Date           : ").append(fmt.format(issuedAt)).append('\n');
        sb.append("Status         : COMMITTED (2-Phase Commit)\n");
        sb.append("--------------------------------------------------\n");
        for (Line line : lines) {
            sb.append(String.format("%-28s x%-3d %10s%n",
                    line.productName() + " (" + line.productId() + ")",
                    line.quantity(), Money.format(line.lineTotalCents())));
            for (Allocation a : allocations) {
                if (a.productId().equals(line.productId())) {
                    sb.append(String.format("    fulfilled from %-12s x%d%n",
                            a.warehouseId(), a.quantity()));
                }
            }
        }
        sb.append("--------------------------------------------------\n");
        sb.append(String.format("%-34s %10s%n", "TOTAL", Money.format(totalCents)));
        sb.append("==================================================\n");
        sb.append("Thank you for shopping with us!\n");
        return sb.toString();
    }
}
