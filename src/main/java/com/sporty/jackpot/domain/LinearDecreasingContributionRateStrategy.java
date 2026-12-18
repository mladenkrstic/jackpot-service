package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/** Subtracts decay percentage points per currency unit of pool growth, stopping at the minimum rate. */
public record LinearDecreasingContributionRateStrategy(BigDecimal startRate, BigDecimal minRate,
                                                       BigDecimal decay) implements ContributionRateStrategy {
    public LinearDecreasingContributionRateStrategy {
        Percentages.check("startRate", startRate);
        Percentages.check("minRate", minRate);
        if (minRate.compareTo(startRate) >= 0) {
            throw new IllegalArgumentException("minRate must be less than startRate");
        }
        if (decay == null || decay.signum() <= 0) {
            throw new IllegalArgumentException("decay must be positive");
        }
    }

    @Override
    public BigDecimal rate(BigDecimal growth) {
        return startRate.subtract(decay.multiply(growth)).max(minRate);
    }
}
