package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/** Increases the chance from its starting value to certainty at the limit, without capping the prize. */
public record LinearIncreasingRewardProbabilityStrategy(BigDecimal initialPool, BigDecimal startChance,
                                                        BigDecimal limit) implements RewardProbabilityStrategy {
    public LinearIncreasingRewardProbabilityStrategy {
        Percentages.check("startChance", startChance);
        if (startChance.compareTo(Percentages.HUNDRED) == 0) {
            throw new IllegalArgumentException("startChance must be less than 100");
        }
        if (limit == null || limit.compareTo(initialPool) <= 0) {
            throw new IllegalArgumentException("limit must exceed initialPool");
        }
    }

    @Override
    public boolean wins(BigDecimal balance, BigDecimal draw) {
        if (balance.compareTo(limit) >= 0) {
            return true;
        }
        // Multiply both sides by the positive span to keep repeating fractions exact.
        BigDecimal left = draw.subtract(startChance).multiply(limit.subtract(initialPool));
        BigDecimal right = Percentages.HUNDRED.subtract(startChance).multiply(balance.subtract(initialPool));
        return left.compareTo(right) < 0;
    }
}
