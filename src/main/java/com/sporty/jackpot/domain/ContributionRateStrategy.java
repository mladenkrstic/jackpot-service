package com.sporty.jackpot.domain;

import java.math.BigDecimal;

/** Determines the percentage to take before adding a stake, using growth since the last reset. */
public interface ContributionRateStrategy {
    /** Return percentage points for the pre-contribution balance minus the initial pool. */
    BigDecimal rate(BigDecimal growth);
}
