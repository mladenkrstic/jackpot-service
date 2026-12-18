package com.sporty.jackpot.persistence;

import com.sporty.jackpot.domain.*;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * Persists facts in the caller's transaction. The immutable bet holds ownership and stake
 * once, so receipts and prizes cannot drift from their original bet.
 */
@Repository
@DependsOnDatabaseInitialization
public class JackpotStore {
    private final JdbcClient db;

    public JackpotStore(JdbcClient db) {
        this.db = db;
    }

    /** Construct every policy after seeding, before the listener or HTTP server starts processing bets. */
    @PostConstruct
    public void validateConfiguration() {
        db.sql("SELECT * FROM jackpot").query(JackpotConfig.class).list().forEach(JackpotConfig::toDomain);
    }

    /** Both writers load the live pool under this lock and hold it through commit. */
    public Optional<Jackpot> lock(String id) {
        return db.sql("SELECT * FROM jackpot WHERE jackpot_id = ? FOR UPDATE")
                .param(id).query(JackpotConfig.class).optional().map(JackpotConfig::toDomain);
    }

    /** A bet is eligible only when the contribution is also visible. */
    public Optional<Bet> contributingBet(String id) {
        return db.sql("SELECT b.* FROM bet b JOIN contribution c ON c.bet_id = b.bet_id WHERE b.bet_id = ?")
                .param(id).query(Bet.class).optional();
    }

    public void insert(Bet bet) {
        db.sql("INSERT INTO bet (bet_id, user_id, jackpot_id, bet_amount) VALUES (?, ?, ?, ?)")
                .params(bet.betId(), bet.userId(), bet.jackpotId(), bet.betAmount()).update();
    }

    public void insert(Contribution receipt) {
        db.sql("INSERT INTO contribution (bet_id, amount, balance_after, created_at) VALUES (?, ?, ?, ?)")
                .params(receipt.bet().betId(), receipt.amount(), receipt.balanceAfter(), receipt.createdAt()).update();
    }

    public void updateBalance(String jackpotId, BigDecimal balance) {
        db.sql("UPDATE jackpot SET balance = ? WHERE jackpot_id = ?").params(balance, jackpotId).update();
    }

    /** Restore losses too. A left join preserves the decision when no prize row was written. */
    public Optional<Evaluation> decision(Bet bet) {
        return db.sql("""
                SELECT e.won, r.amount, r.created_at
                  FROM evaluation e LEFT JOIN reward r ON r.bet_id = e.bet_id
                 WHERE e.bet_id = ?
                """).param(bet.betId()).query((rs, row) -> new Evaluation(bet.betId(),
                rs.getBoolean("won") ? new Reward(bet.betId(), bet.userId(), bet.jackpotId(),
                        rs.getBigDecimal("amount"), rs.getObject("created_at", Instant.class)) : null)).optional();
    }

    public void insert(Evaluation decision) {
        db.sql("INSERT INTO evaluation (bet_id, won) VALUES (?, ?)").params(decision.betId(), decision.isWon()).update();
    }

    public void insert(Reward reward) {
        db.sql("INSERT INTO reward (bet_id, amount, created_at) VALUES (?, ?, ?)")
                .params(reward.betId(), reward.amount(), reward.createdAt()).update();
    }
}
