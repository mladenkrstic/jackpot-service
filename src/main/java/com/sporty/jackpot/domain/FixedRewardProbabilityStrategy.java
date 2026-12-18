package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/** Keeps the chance independent of the amount staked and the size of the prize. Ties lose. */
public record FixedRewardProbabilityStrategy(BigDecimal chance) implements RewardProbabilityStrategy {
    public FixedRewardProbabilityStrategy {
        Percentages.check("chance", chance);
    }

    @Override
    public boolean wins(BigDecimal balance, BigDecimal draw) {
        return draw.compareTo(chance) < 0;
    }
}
