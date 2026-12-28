package com.kylo.ecommerce.model;

/** Formats amounts stored in cents as dollars, e.g. 89900 -> $899.00. */
public final class Money {
    private Money() {
    }

    public static String format(long cents) {
        long dollars = cents / 100;
        long remainder = Math.abs(cents % 100);
        return String.format("$%d.%02d", dollars, remainder);
    }
}
