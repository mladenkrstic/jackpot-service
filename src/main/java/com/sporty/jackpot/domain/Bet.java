package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/**
 * The global bet ID binds one owner, pool and stake. Canonical cents make record equality
 * suitable for detecting redeliveries even when publishers use different decimal scales.
 */
public record Bet(String betId, String userId, String jackpotId, BigDecimal betAmount) {
    public Bet {
        if (betId == null || !betId.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("Invalid betId");
        }
        requireId(userId, "userId");
        requireId(jackpotId, "jackpotId");
        if (betAmount == null || betAmount.signum() <= 0 || betAmount.scale() > 2
                || betAmount.compareTo(new BigDecimal("9999999999999999.99")) > 0) {
            throw new IllegalArgumentException("Invalid betAmount");
        }
        betAmount = betAmount.setScale(2);
    }

    private static void requireId(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalArgumentException("Invalid " + field);
        }
    }
}
