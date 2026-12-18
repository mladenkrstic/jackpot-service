package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/**
 * Compares an externally supplied draw in [0, 100) to the live chance. Keeping the comparison
 * here lets a policy represent fractional probabilities without rounding a quotient.
 */
public interface RewardProbabilityStrategy {
    /** The caller supplies the live balance and a fresh draw. Equality with the threshold loses. */
    boolean wins(BigDecimal balance, BigDecimal draw);
}
