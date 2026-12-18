package com.sporty.jackpot.persistence;

import com.sporty.jackpot.domain.*;

import java.math.BigDecimal;

/**
 * Maps one configuration row to independent policies. Only the selected constructors validate
 * their parameters, so an unused limit or floor can never affect a fixed rule.
 */
public record JackpotConfig(String jackpotId, BigDecimal initialPool, BigDecimal balance,
                            String contributionPolicy, BigDecimal rate, BigDecimal minRate, BigDecimal decay,
                            String rewardPolicy, BigDecimal chance, BigDecimal winLimit) {
    /** Include the offending pool in startup errors, even when several pools use the same rule. */
    public Jackpot toDomain() {
        try {
            ContributionRateStrategy contribution = switch (contributionPolicy) {
                case "FIXED" -> new FixedContributionRateStrategy(rate);
                case "LINEAR" -> new LinearDecreasingContributionRateStrategy(rate, minRate, decay);
                default -> throw new IllegalArgumentException("Unknown contributionPolicy " + contributionPolicy);
            };
            RewardProbabilityStrategy reward = switch (rewardPolicy) {
                case "FIXED" -> new FixedRewardProbabilityStrategy(chance);
                case "LINEAR" -> new LinearIncreasingRewardProbabilityStrategy(initialPool, chance, winLimit);
                default -> throw new IllegalArgumentException("Unknown rewardPolicy " + rewardPolicy);
            };
            return new Jackpot(jackpotId, initialPool, balance, contribution, reward);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Jackpot " + jackpotId + ": " + error.getMessage(), error);
        }
    }
}
