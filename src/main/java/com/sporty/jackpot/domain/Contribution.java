package com.sporty.jackpot.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** Immutable receipt for a stake. Its balance is historical, even if another bet wins before evaluation. */
public record Contribution(Bet bet, BigDecimal amount, BigDecimal balanceAfter, Instant createdAt) {
}
