package com.sporty.jackpot.application;

import com.sporty.jackpot.domain.Bet;
import com.sporty.jackpot.domain.Contribution;
import com.sporty.jackpot.domain.Evaluation;
import com.sporty.jackpot.domain.Jackpot;
import com.sporty.jackpot.persistence.JackpotStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Optional;

/**
 * Serializes contributions and draws on the same jackpot. Only immutable ownership is read
 * before locking during evaluation. Each method returns after its database transaction completes.
 */
@Service
public class JackpotService {
    private final JackpotStore store;
    private final TransactionTemplate transactions;
    private final DrawSource draws;
    private final Clock clock;

    public JackpotService(JackpotStore store, TransactionTemplate transactions, DrawSource draws, Clock clock) {
        this.store = store;
        this.transactions = transactions;
        this.draws = draws;
        this.clock = clock;
    }

    /** A cross-pool race can only be resolved by the global bet key. Read the winner after rollback. */
    public ContributionResult contribute(Bet bet) {
        try {
            return transactions.execute(status -> apply(bet));
        } catch (DuplicateKeyException race) {
            Bet original = store.contributingBet(bet.betId()).orElseThrow(() -> race);
            return classify(original, bet);
        }
    }

    private ContributionResult apply(Bet bet) {
        Optional<Jackpot> pool = store.lock(bet.jackpotId());
        Optional<Bet> original = store.contributingBet(bet.betId());
        if (original.isPresent()) {
            return classify(original.get(), bet);
        }
        if (pool.isEmpty()) {
            return ContributionResult.UNKNOWN_JACKPOT;
        }

        store.insert(bet);
        Contribution receipt = pool.get().contribute(bet, clock.instant());
        store.insert(receipt);
        store.updateBalance(bet.jackpotId(), receipt.balanceAfter());
        return ContributionResult.APPLIED;
    }

    private ContributionResult classify(Bet original, Bet incoming) {
        return original.equals(incoming) ? ContributionResult.DUPLICATE : ContributionResult.CONFLICT;
    }

    /** Empty means no committed contribution yet. Recheck the decision under lock before drawing. */
    public Optional<Evaluation> evaluate(String betId) {
        return transactions.execute(status -> store.contributingBet(betId).map(bet -> {
            Jackpot pool = store.lock(bet.jackpotId()).orElseThrow();
            return store.decision(bet).orElseGet(() -> settle(pool, bet));
        }));
    }

    private Evaluation settle(Jackpot pool, Bet bet) {
        Evaluation result = pool.evaluate(bet, draws.next(), clock.instant());
        store.insert(result);
        if (result.isWon()) {
            store.insert(result.reward());
            store.updateBalance(bet.jackpotId(), pool.balance());
        }
        return result;
    }
}
