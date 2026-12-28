package com.kylo.ecommerce.model;

/** A product in the global catalogue. Prices are in Ethiopian birr (ETB), stored in santim to avoid
 *  floating-point rounding errors in money calculations. */
public record Product(String id, String name, long priceCents) {
}
