package com.sporty.jackpot.domain;

/** A final decision. A null reward represents a recorded loss, distinct from an unevaluated bet. */
public record Evaluation(String betId, Reward reward) {
    /** Even a zero-valued pool can produce a win. */
    public boolean isWon() {
        return reward != null;
    }
}
