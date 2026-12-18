package com.sporty.jackpot;

import com.fasterxml.jackson.databind.JsonNode;
import com.sporty.jackpot.application.DrawSource;
import com.sporty.jackpot.domain.Bet;
import com.sporty.jackpot.persistence.JackpotConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Observes committed H2 rows through fresh reads. Polling helpers never publish, draw or mutate the pool. */
abstract class FlowFixture extends HttpFixture {
    static final Instant NOW = Instant.parse("2026-02-01T08:09:10Z");

    /** Only time and the draw are controlled. The HTTP, Kafka and database stack is unmodified. */
    @TestConfiguration
    static class Controls {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        @Primary
        ScriptedDraw scriptedDraw() {
            return new ScriptedDraw();
        }
    }

    /** Thread-safe draw counter exposes accidental second evaluations even when outcomes would be identical. */
    static final class ScriptedDraw implements DrawSource {
        final AtomicInteger calls = new AtomicInteger();
        volatile BigDecimal value;

        @Override
        public BigDecimal next() {
            calls.incrementAndGet();
            return value;
        }
    }

    /** Joined historical facts, including the original stake and owner rather than the latest live balance. */
    record Receipt(Bet bet, BigDecimal amount, BigDecimal snapshot, Instant created) {
    }

    @Autowired
    JdbcTemplate db;
    @Autowired
    ScriptedDraw draw;

    void seed(JackpotConfig config) {
        db.update("""
                INSERT INTO jackpot (jackpot_id, initial_pool, balance, contribution_policy, rate, min_rate,
                                     decay, reward_policy, chance, win_limit) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, config.jackpotId(), config.initialPool(), config.balance(), config.contributionPolicy(),
                config.rate(), config.minRate(), config.decay(), config.rewardPolicy(), config.chance(), config.winLimit());
    }

    void submit(String id, String pool, String stake) {
        var accepted = post("/bets", body(id, pool, stake), 202);
        assertThat(accepted.size()).isOne();
        assertThat(accepted.path("betId").asText()).isEqualTo(id);
    }

    JsonNode evaluate(String id) {
        var result = post("/bets/" + id + "/evaluation", null, 200);
        assertThat(result.path("betId").asText()).isEqualTo(id);
        assertThat(result.path("won").isBoolean()).isTrue();
        return result;
    }

    void pending(String id) {
        var response = post("/bets/" + id + "/evaluation", null, 404);
        assertThat(response.path("code").asText()).isEqualTo("NO_CONTRIBUTION");
        assertThat(count("evaluation")).isZero();
        assertThat(count("reward")).isZero();
        assertThat(draw.calls).hasValue(0);
    }

    int count(String table) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    BigDecimal balance(String pool) {
        return db.queryForObject("SELECT balance FROM jackpot WHERE jackpot_id = ?", BigDecimal.class, pool);
    }

    List<Receipt> receipts(String id) {
        return db.query("""
                SELECT b.*, c.amount, c.balance_after, c.created_at
                FROM bet b JOIN contribution c ON b.bet_id = c.bet_id WHERE b.bet_id = ?
                """, (rs, row) -> new Receipt(
                new Bet(rs.getString("bet_id"), rs.getString("user_id"), rs.getString("jackpot_id"),
                        rs.getBigDecimal("bet_amount")), rs.getBigDecimal("amount"),
                rs.getBigDecimal("balance_after"), rs.getObject("created_at", Instant.class)), id);
    }

    /** Await exactly one receipt and the expected live balance. Failure messages include the last observed state. */
    void awaitReceipt(Bet expected, String amount, String snapshot) {
        await().alias("receipt for " + expected).atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            List<Receipt> rows = receipts(expected.betId());
            BigDecimal live = balance(expected.jackpotId());
            assertThat(rows).as("receipts %s live %s", rows, live).hasSize(1);
            Receipt row = rows.getFirst();
            assertThat(row.bet()).isEqualTo(expected);
            assertThat(row.amount()).as("receipt %s", row).isEqualByComparingTo(amount);
            assertThat(row.snapshot()).as("receipt %s", row).isEqualByComparingTo(snapshot);
            assertThat(row.created()).isEqualTo(NOW);
            assertThat(live).as("pool %s", expected.jackpotId()).isEqualByComparingTo(snapshot);
        });
    }

    void submitAndAwait(String id, String pool, String stake, String amount, String snapshot) {
        submit(id, pool, stake);
        awaitReceipt(Cases.bet(id, pool, stake), amount, snapshot);
    }

    void assertReward(String id, String pool, String amount) {
        var prize = db.queryForMap("""
                SELECT b.user_id, b.jackpot_id, r.amount, r.created_at
                FROM reward r JOIN bet b ON b.bet_id = r.bet_id WHERE r.bet_id = ?
                """, id);
        assertThat(prize).containsEntry("USER_ID", "user-1").containsEntry("JACKPOT_ID", pool);
        assertThat((BigDecimal) prize.get("AMOUNT")).isEqualByComparingTo(amount);
        assertThat(((java.time.OffsetDateTime) prize.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
    }

    /** Start independent requests or transactions together and propagate worker failures to the test thread. */
    static <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        var start = new CyclicBarrier(2);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = threads.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return first.call();
            });
            var b = threads.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return second.call();
            });
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        }
    }
}
