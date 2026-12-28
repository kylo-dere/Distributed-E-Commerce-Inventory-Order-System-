package com.kylo.ecommerce.model;

/** A product in the global catalogue. Prices are stored in cents to avoid
 *  floating-point rounding errors in money calculations. */
public record Product(String id, String name, long priceCents) {
}
