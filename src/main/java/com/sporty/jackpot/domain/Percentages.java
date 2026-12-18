package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/** Common bounds for the two policy families. Rates and chances are expressed in percentage points. */
final class Percentages {
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private Percentages() {
    }

    static void check(String name, BigDecimal value) {
        if (value == null || value.signum() < 0 || value.compareTo(HUNDRED) > 0) {
            throw new IllegalArgumentException(name + " must be between 0 and 100");
        }
    }
}
