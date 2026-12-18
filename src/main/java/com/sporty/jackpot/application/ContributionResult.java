package com.sporty.jackpot.application;

/** Terminal consumer outcomes. Only a new contribution changes the pool. Failures instead propagate for retry. */
public enum ContributionResult {
    APPLIED, DUPLICATE, CONFLICT, UNKNOWN_JACKPOT
}
