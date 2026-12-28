package com.kylo.ecommerce.model;

/**
 * The answer one warehouse node gives to a stock query: how many units of a
 * product are available (on hand minus units reserved by prepared
 * transactions) in that node's fragment.
 */
public record StockSnapshot(String warehouseId, String productId, String productName,
                            long priceCents, int availableQuantity) {
}
