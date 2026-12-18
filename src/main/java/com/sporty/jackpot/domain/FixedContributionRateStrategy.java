package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/** Applies the same share of every stake, including the valid zero and full-stake extremes. */
public record FixedContributionRateStrategy(BigDecimal percentage) implements ContributionRateStrategy {
    public FixedContributionRateStrategy {
        Percentages.check("rate", percentage);
    }

    @Override
    public BigDecimal rate(BigDecimal growth) {
        return percentage;
    }
}
