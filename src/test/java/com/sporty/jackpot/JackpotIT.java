package com.sporty.jackpot;

import com.fasterxml.jackson.databind.JsonNode;
import com.sporty.jackpot.application.JackpotService;
import com.sporty.jackpot.domain.Bet;
import com.sporty.jackpot.persistence.JackpotConfig;
import com.sporty.jackpot.persistence.JackpotStore;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.ConfluentKafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.sporty.jackpot.Cases.*;
import static com.sporty.jackpot.application.ContributionResult.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** Runs independent HTTP, Kafka and storage scenarios on the production schema and a dynamically mapped broker. */
@Testcontainers
@DirtiesContext
@Import(FlowFixture.Controls.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "logging.level.org.apache.kafka=WARN")
@Sql({"/reset.sql", "/data.sql"})
class JackpotIT extends FlowFixture {
    @Container
    static final ConfluentKafkaContainer KAFKA = new ConfluentKafkaContainer(IMAGE);

    @DynamicPropertySource
    static void broker(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    JackpotService service;
    @Autowired
    JackpotStore store;
    @Autowired
    KafkaListenerEndpointRegistry registry;
    private KafkaProbe probe;

    @BeforeEach
    void resetDraw() {
        draw.calls.set(0);
        draw.value = decimal("42");
    }

    private KafkaProbe kafka() throws Exception {
        if (probe == null) {
            probe = new KafkaProbe(KAFKA.getBootstrapServers());
        }
        return probe;
    }

    @AfterEach
    void closeProbe() {
        if (probe != null) {
            probe.close();
        }
    }

    /**
     * AC-01, AC-03, AC-04 and AC-09. Publish once, await a committed receipt, then evaluate twice.
     * Each row verifies ownership, exact arithmetic, unchanged snapshots, replay and payout or loss.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("com.sporty.jackpot.Cases#scenarios")
    void contributionAndDraw(Scenario row) {
        seed(row.config());
        draw.value = decimal(row.draw());
        submitAndAwait("a", "pool", row.stake(), row.amount(), row.snapshot());
        assertThat(count("bet")).isOne();
        assertThat(count("contribution")).isOne();
        assertThat(count("evaluation")).isZero();
        assertThat(count("reward")).isZero();
        assertThat(draw.calls).hasValue(0);

        var result = evaluate("a");
        assertThat(evaluate("a")).isEqualTo(result);
        assertThat(result.get("won").booleanValue()).isEqualTo(row.wins());
        assertThat(draw.calls).hasValue(1);
        assertThat(count("evaluation")).isOne();
        assertThat(db.queryForObject("SELECT won FROM evaluation WHERE bet_id='a'", Boolean.class)).isEqualTo(row.wins());
        assertThat(receipts("a").getFirst().snapshot()).isEqualByComparingTo(row.snapshot());
        assertThat(balance("classic")).isEqualByComparingTo("1000");
        if (row.wins()) {
            assertThat(result.get("rewardAmount").decimalValue()).isEqualByComparingTo(row.snapshot());
            assertThat(count("reward")).isOne();
            assertReward("a", "pool", row.snapshot());
            assertThat(balance("pool")).isEqualByComparingTo(row.config().initialPool());
        } else {
            assertThat(result.has("rewardAmount")).isFalse();
            assertThat(count("reward")).isZero();
            assertThat(balance("pool")).isEqualByComparingTo(row.snapshot());
        }
    }

    /** The same startup scan used after SQL seeding must diagnose the bad pool and specific active parameter. */
    @ParameterizedTest(name = "{0} -> startup rejects {2} in pool")
    @MethodSource("com.sporty.jackpot.Cases#invalidConfigurations")
    void rejectsBadPolicy(String name, JackpotConfig config, String parameter) {
        seed(config);
        assertThatIllegalArgumentException().isThrownBy(store::validateConfiguration)
                .withMessageContaining("pool").withMessageContaining(parameter);
        assertThat(count("bet")).isZero();
    }

    /** AC-07. For malformed input, verify HTTP 400 and unchanged broker end offsets before checking H2. */
    @ParameterizedTest(name = "{0} -> 400, no publication")
    @MethodSource("com.sporty.jackpot.Cases#invalidRequests")
    void invalidSubmission(String name, String json) throws Exception {
        var before = kafka().ends();
        assertThat(post("/bets", json, 400).path("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(kafka().ends()).isEqualTo(before);
        assertThat(count("bet")).isZero();
        assertThat(count("contribution")).isZero();
        assertThat(balance("classic")).isEqualByComparingTo("1000");
        pending("bad");
    }

    /** Extra body or query data cannot override a payout or trigger a draw, even for an eligible bet. */
    @Test
    void refusesClientPayout() {
        submitAndAwait("a", "classic", "20", "1", "1001");
        var path = "/bets/a/evaluation";
        assertThat(post(path, "{\"rewardAmount\":1}", 400).path("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(post(path + "?draw=0", null, 400).path("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(draw.calls).hasValue(0);
        assertThat(count("evaluation")).isZero();
    }

    /** AC-02. A receives B's intervening growth. Replaying A after B's draw cannot re-award or erase a new pool. */
    @Test
    void livePrizeAndResetEligibility() {
        submitAndAwait("a", "always-win", "20", "1", "1001");
        submitAndAwait("b", "always-win", "100", "5", "1006");
        JsonNode first = evaluate("a");
        assertThat(first.path("rewardAmount").decimalValue()).isEqualByComparingTo("1006");
        assertReward("a", "always-win", "1006");
        assertThat(receipts("a").getFirst().snapshot()).isEqualByComparingTo("1001");
        assertThat(evaluate("a")).isEqualTo(first);
        assertThat(count("reward")).isOne();
        assertThat(balance("always-win")).isEqualByComparingTo("1000");
        assertThat(evaluate("b").get("rewardAmount").decimalValue()).isEqualByComparingTo("1000");
        assertReward("b", "always-win", "1000");
        submitAndAwait("c", "always-win", "40", "2", "1002");
        assertThat(evaluate("a")).isEqualTo(first);
        assertThat(balance("always-win")).isEqualByComparingTo("1002");
        assertThat(draw.calls).hasValue(2);
    }

    /** AC-05. Pause all partitions, evaluate before consumption, then resume and replay an equivalent decimal stake. */
    @Test
    void pendingThenRedelivery() throws Exception {
        var listener = registry.getListenerContainer("contributions");
        listener.pause();
        try {
            await().atMost(Duration.ofSeconds(20)).until(listener::isContainerPaused);
            submit("same", "classic", "20");
            pending("same");
        } finally {
            listener.resume();
        }
        awaitReceipt(bet("same", "classic", "20"), "1", "1001");
        var before = kafka().ends();
        submit("same", "classic", "20.00");
        kafka().awaitProcessed(before);
        assertThat(count("contribution")).isOne();
        assertThat(balance("classic")).isEqualByComparingTo("1001");
        var loss = evaluate("same");
        assertThat(loss.path("won").asBoolean()).isFalse();
        assertThat(evaluate("same")).isEqualTo(loss);
        var replay = kafka().ends();
        submit("same", "classic", "20");
        kafka().awaitProcessed(replay);
        assertThat(evaluate("same")).isEqualTo(loss);
        assertThat(count("evaluation")).isOne();
        assertThat(count("reward")).isZero();
        assertThat(draw.calls).hasValue(1);
        assertThat(balance("classic")).isEqualByComparingTo("1001");
    }

    /** AC-05. Change one field after a committed decision. Acknowledged conflicts must leave the first bet intact. */
    @ParameterizedTest(name = "{0} -> 202 then conflict, original retained")
    @MethodSource("com.sporty.jackpot.Cases#conflicts")
    void fieldConflict(String name, Bet changed) throws Exception {
        submitAndAwait("same", "classic", "20", "1", "1001");
        var original = evaluate("same");
        var before = kafka().ends();
        post("/bets", JSON.writeValueAsString(changed), 202);
        kafka().awaitProcessed(before);
        assertThat(store.contributingBet("same")).contains(bet("same", "classic", "20"));
        assertThat(count("bet")).isOne();
        assertThat(count("contribution")).isOne();
        assertThat(balance("classic")).isEqualByComparingTo("1001");
        assertThat(balance("always-win")).isEqualByComparingTo("1000");
        assertThat(evaluate("same")).isEqualTo(original);
        assertThat(draw.calls).hasValue(1);
    }

    /** AC-07. After the unknown-pool record is committed in Kafka, prove no new pool, bet or decision exists. */
    @Test
    void unknownJackpot() throws Exception {
        var before = kafka().ends();
        submit("missing", "unknown", "20");
        kafka().awaitProcessed(before);
        assertThat(count("jackpot")).isEqualTo(6);
        assertThat(count("bet")).isZero();
        assertThat(count("contribution")).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM jackpot WHERE balance <> initial_pool", Integer.class)).isZero();
        pending("missing");
    }

    private String example() throws Exception {
        return new ClassPathResource("bet-submitted.json").getContentAsString(StandardCharsets.UTF_8);
    }

    /** Inspect the raw event from HTTP against a separate JSON fixture, including key and absence of Java headers. */
    @Test
    void publishesStableJson() throws Exception {
        var before = kafka().ends();
        submitAndAwait("bet-1", "always-win", "20.00", "1", "1001");
        assertThat(JSON.readTree(kafka().publishedJson(before, "always-win"))).isEqualTo(JSON.readTree(example()));
    }

    /** Send the fixture without the service serializer. The production deserializer must construct the right bet. */
    @Test
    void consumesExample() throws Exception {
        kafka().sendRaw("always-win", example());
        awaitReceipt(bet("bet-1", "always-win", "20.00"), "1", "1001");
        assertThat(draw.calls).hasValue(0);
    }

    /** Unreadable JSON and semantically invalid stakes must advance their offsets without blocking a valid successor. */
    @ParameterizedTest(name = "{0} -> commit without contribution")
    @MethodSource("com.sporty.jackpot.Cases#invalidRequests")
    void discardsInvalidEvents(String name, String payload) throws Exception {
        var before = kafka().ends();
        kafka().sendRaw("classic", payload);
        kafka().awaitProcessed(before);
        assertThat(count("bet")).isZero();
        assertThat(count("contribution")).isZero();
        assertThat(balance("classic")).isEqualByComparingTo("1000");
        submitAndAwait("next", "classic", "20", "1", "1001");
    }

    /** AC-06. Two real callers race on one ID. Only the first draw can persist a win or loss and change the pool. */
    @ParameterizedTest(name = "{0} -> two identical responses, one draw")
    @ValueSource(strings = {"always-win", "always-lose"})
    void checksUnderLockBeforeDrawing(String pool) throws Exception {
        submitAndAwait("a", pool, "20", "1", "1001");
        var results = race(() -> evaluate("a"), () -> evaluate("a"));
        assertThat(results.getFirst()).isEqualTo(results.getLast());
        boolean wins = pool.equals("always-win");
        assertThat(results.getFirst().path("won").asBoolean()).isEqualTo(wins);
        assertThat(draw.calls).hasValue(1);
        assertThat(count("evaluation")).isOne();
        assertThat(count("reward")).isEqualTo(wins ? 1 : 0);
        assertThat(balance(pool)).isEqualByComparingTo(wins ? "1000" : "1001");
        if (wins) {
            assertThat(results.getFirst().get("rewardAmount").decimalValue()).isEqualByComparingTo("1001");
            assertReward("a", pool, "1001");
        } else {
            assertThat(results.getFirst().has("rewardAmount")).isFalse();
        }
    }

    /** AC-08. Independent database transactions bypass Kafka ordering. Both amounts must appear in serial snapshots. */
    @Test
    void bothContributionOrders() throws Exception {
        var results = race(() -> service.contribute(bet("a", "classic", "20")),
                           () -> service.contribute(bet("b", "classic", "100")));
        assertThat(results).containsExactly(APPLIED, APPLIED);
        assertThat(count("contribution")).isEqualTo(2);
        var a = receipts("a").getFirst();
        var b = receipts("b").getFirst();
        assertThat(a.amount()).isEqualByComparingTo("1");
        assertThat(b.amount()).isEqualByComparingTo("5");
        if (a.snapshot().compareTo(decimal("1001")) == 0) {
            assertThat(b.snapshot()).isEqualByComparingTo("1006");
        } else {
            assertThat(a.snapshot()).isEqualByComparingTo("1006");
            assertThat(b.snapshot()).isEqualByComparingTo("1005");
        }
        assertThat(balance("classic")).isEqualByComparingTo("1006");
        assertThat(balance("always-win")).isEqualByComparingTo("1000");
        assertThat(draw.calls).hasValue(0);
    }

    /** AC-10. At the exact limit two different HTTP evaluations must split into a single 2000 prize and a loss. */
    @Test
    void limitCanPayOnlyOnce() throws Exception {
        submitAndAwait("a", "rising-odds", "10000", "500", "1500");
        submitAndAwait("b", "rising-odds", "10000", "500", "2000");
        assertThat(draw.calls).hasValue(0);
        var decisions = race(() -> evaluate("a"), () -> evaluate("b"));
        assertThat(decisions).extracting(node -> node.get("won").asBoolean()).containsExactlyInAnyOrder(true, false);
        var winner = decisions.stream().filter(node -> node.has("rewardAmount")).findFirst().orElseThrow();
        assertThat(winner.get("rewardAmount").decimalValue()).isEqualByComparingTo("2000");
        assertReward(winner.get("betId").asText(), "rising-odds", "2000");
        assertThat(count("reward")).isOne();
        assertThat(count("evaluation")).isEqualTo(2);
        assertThat(balance("rising-odds")).isEqualByComparingTo("1000");
        assertThat(draw.calls).hasValue(2);
    }

    /** A separately committed bet racing a winning HTTP call must end up either in that payout or in the next pool. */
    @Test
    void contributionAroundDraw() throws Exception {
        submitAndAwait("a", "always-win", "20", "1", "1001");
        var results = race(() -> evaluate("a").get("rewardAmount").decimalValue(),
                () -> {
                    assertThat(service.contribute(bet("b", "always-win", "100"))).isEqualTo(APPLIED);
                    return receipts("b").getFirst().snapshot();
                });
        assertThat(results.getFirst().setScale(2)).isIn(decimal("1001.00"), decimal("1006.00"));
        assertThat(results.getFirst().add(balance("always-win"))).isEqualByComparingTo("2006");
        assertThat(results.getLast()).isEqualByComparingTo(
                results.getFirst().compareTo(decimal("1001")) == 0 ? "1005" : "1006");
        assertThat(receipts("a").getFirst().snapshot()).isEqualByComparingTo("1001");
        assertThat(count("reward")).isOne();
    }

    /** Concurrent inserts for the same global ID must classify duplicates or conflicts, even across different locks. */
    @ParameterizedTest(name = "competing pool {0} -> exactly one bet and one increment")
    @ValueSource(strings = {"classic", "always-win"})
    void uniqueKeyRace(String secondPool) throws Exception {
        var results = race(() -> service.contribute(bet("a", "classic", "20.00")),
                () -> service.contribute(bet("a", secondPool, "20")));
        assertThat(results).containsExactlyInAnyOrder(APPLIED, secondPool.equals("classic") ? DUPLICATE : CONFLICT);
        assertThat(count("bet")).isOne();
        assertThat(count("contribution")).isOne();
        var owner = store.contributingBet("a").orElseThrow().jackpotId();
        assertThat(balance(owner)).isEqualByComparingTo("1001");
        assertThat(balance("classic").add(balance("always-win"))).isEqualByComparingTo("2001");
    }

    /**
     * Reject the final SQL write on an actual Kafka delivery. Observe the failed attempt before lifting the
     * constraint. A single publication must then yield one receipt and a committed offset without client retries.
     */
    @Test
    void retriesDeliveryAfterRollback(@Autowired DefaultErrorHandler handler) throws Exception {
        var failed = new AtomicBoolean();
        var before = kafka().ends();
        handler.setRetryListeners((record, error, attempt) -> failed.set(true));
        db.execute("ALTER TABLE jackpot ADD CONSTRAINT no_delivery CHECK (balance = initial_pool)");
        try {
            submit("retry", "classic", "20");
            await().alias("Kafka listener rolled back").atMost(Duration.ofSeconds(15)).untilTrue(failed);
            assertThat(count("bet")).isZero();
            assertThat(count("contribution")).isZero();
            assertThat(balance("classic")).isEqualByComparingTo("1000");
        } finally {
            db.execute("ALTER TABLE jackpot DROP CONSTRAINT no_delivery");
            handler.setRetryListeners();
        }
        awaitReceipt(bet("retry", "classic", "20"), "1", "1001");
        kafka().awaitProcessed(before);
    }

    /** A temporary H2 constraint rejects the final balance write. Neither earlier insert can survive the rollback. */
    @Test
    void contributionRollback() {
        Bet bet = bet("a", "classic", "20");
        db.execute("ALTER TABLE jackpot ADD CONSTRAINT no_growth CHECK (balance = initial_pool)");
        try {
            assertThatThrownBy(() -> service.contribute(bet)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(count("bet")).isZero();
            assertThat(count("contribution")).isZero();
            assertThat(balance("classic")).isEqualByComparingTo("1000");
        } finally {
            db.execute("ALTER TABLE jackpot DROP CONSTRAINT no_growth");
        }
        assertThat(service.contribute(bet)).isEqualTo(APPLIED);
        assertThat(count("contribution")).isOne();
        assertThat(balance("classic")).isEqualByComparingTo("1001");
    }

    /** Reject a reset after storing the win. A retry must still find the live prize and no stale decision. */
    @Test
    void evaluationRollback() {
        submitAndAwait("a", "always-win", "20", "1", "1001");
        db.execute("ALTER TABLE jackpot ADD CONSTRAINT no_reset CHECK (jackpot_id <> 'always-win' OR balance > 1000)");
        try {
            assertThatThrownBy(() -> service.evaluate("a")).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(count("evaluation")).isZero();
            assertThat(count("reward")).isZero();
            assertThat(balance("always-win")).isEqualByComparingTo("1001");
        } finally {
            db.execute("ALTER TABLE jackpot DROP CONSTRAINT no_reset");
        }
        assertThat(evaluate("a").get("rewardAmount").decimalValue()).isEqualByComparingTo("1001");
        assertThat(count("evaluation")).isOne();
        assertThat(count("reward")).isOne();
        assertThat(balance("always-win")).isEqualByComparingTo("1000");
    }
}
