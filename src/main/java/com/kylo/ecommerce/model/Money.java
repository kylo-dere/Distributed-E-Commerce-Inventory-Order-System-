package com.kylo.ecommerce.model;

import java.util.Locale;

/**
 * Formats amounts stored in santim (1 birr = 100 santim) as Ethiopian
 * birr, e.g. 14500000 -> "ETB 145,000.00".
 */
public final class Money {
    private Money() {
    }

    public static String format(long santim) {
        long birr = santim / 100;
        long remainder = Math.abs(santim % 100);
        return String.format(Locale.US, "ETB %,d.%02d", birr, remainder);
    }
}
