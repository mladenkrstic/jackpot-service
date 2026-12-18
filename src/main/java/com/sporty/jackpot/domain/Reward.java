package com.sporty.jackpot.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** One winner's entitlement to the full pool before reset, with ownership taken from the contributing bet. */
public record Reward(String betId, String userId, String jackpotId, BigDecimal amount, Instant createdAt) {
}
