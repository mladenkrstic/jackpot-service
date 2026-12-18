package com.sporty.jackpot.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * Owns a single pool during one operation. Contributions capture the new balance immediately.
 * A later evaluation sees the live balance and only a win can take it back to the initial pool.
 */
public final class Jackpot {
    private final String id;
    private final BigDecimal initialPool;
    private final ContributionRateStrategy contributions;
    private final RewardProbabilityStrategy rewards;
    private BigDecimal balance;

    public Jackpot(String id, BigDecimal initialPool, BigDecimal balance,
                   ContributionRateStrategy contributions, RewardProbabilityStrategy rewards) {
        if (initialPool.signum() < 0) {
            throw new IllegalArgumentException("initialPool cannot be negative");
        }
        if (balance.compareTo(initialPool) < 0) {
            throw new IllegalArgumentException("balance cannot be below initialPool");
        }
        this.id = id;
        this.initialPool = initialPool;
        this.balance = balance;
        this.contributions = contributions;
        this.rewards = rewards;
    }

    public BigDecimal balance() {
        return balance;
    }

    /** Round just the final share, once. A receipt for a zero-cent share still qualifies for a draw. */
    public Contribution contribute(Bet bet, Instant now) {
        checkPool(bet);
        BigDecimal rate = contributions.rate(balance.subtract(initialPool));
        BigDecimal amount = bet.betAmount().multiply(rate).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        balance = balance.add(amount);
        return new Contribution(bet, amount, balance, now);
    }

    /** The caller must first establish that this contributing bet has no committed decision. */
    public Evaluation evaluate(Bet bet, BigDecimal draw, Instant now) {
        checkPool(bet);
        if (!rewards.wins(balance, draw)) {
            return new Evaluation(bet.betId(), null);
        }
        Reward prize = new Reward(bet.betId(), bet.userId(), id, balance, now);
        balance = initialPool;
        return new Evaluation(bet.betId(), prize);
    }

    private void checkPool(Bet bet) {
        if (!id.equals(bet.jackpotId())) {
            throw new IllegalArgumentException("Bet belongs to a different jackpot");
        }
    }
}
