package com.sporty.jackpot.kafka;

import java.math.BigDecimal;

/** Stable JSON on jackpot-bets. No HTTP classes, type headers or server-calculated amounts cross the broker. */
public record BetSubmittedEvent(String betId, String userId, String jackpotId, BigDecimal betAmount) {
    public static final String TOPIC = "jackpot-bets";
}
