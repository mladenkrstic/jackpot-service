package com.sporty.jackpot;

import com.sporty.jackpot.domain.*;
import com.sporty.jackpot.persistence.JackpotConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.stream.Stream;

import static com.sporty.jackpot.Cases.*;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** Checks the arithmetic and ownership of each receipt and prize without Spring, persistence or randomness. */
class PolicyTest {
    private static final Instant NOW = Instant.parse("2026-01-01T12:34:56Z");

    /**
     * Start at each row's live balance, apply its stake and draw exactly at the stated value.
     * Check snapshot, prize and final pool independently to catch early rounding and premature resets.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("com.sporty.jackpot.Cases#scenarios")
    void contributionAndDraw(Scenario scenario) {
        Jackpot jackpot = scenario.config().toDomain();
        Bet bet = bet("a", "pool", scenario.stake());
        Contribution receipt = jackpot.contribute(bet, NOW);
        assertThat(receipt.bet()).isEqualTo(bet);
        assertThat(receipt.amount()).isEqualByComparingTo(scenario.amount()).hasScaleOf(2);
        assertThat(receipt.createdAt()).isEqualTo(NOW);
        assertThat(jackpot.balance()).isEqualByComparingTo(scenario.snapshot());

        Evaluation result = jackpot.evaluate(bet, decimal(scenario.draw()), NOW.plusSeconds(1));
        assertThat(result.betId()).isEqualTo("a");
        assertThat(result.isWon()).isEqualTo(scenario.wins());
        assertThat(receipt.balanceAfter()).isEqualByComparingTo(scenario.snapshot());
        if (scenario.wins()) {
            Reward reward = result.reward();
            assertThat(reward.amount()).isEqualByComparingTo(scenario.snapshot());
            assertThat(reward).isEqualTo(new Reward("a", "user-1", "pool", reward.amount(), NOW.plusSeconds(1)));
            assertThat(jackpot.balance()).isEqualByComparingTo(scenario.config().initialPool());
        } else {
            assertThat(result.reward()).isNull();
            assertThat(jackpot.balance()).isEqualByComparingTo(scenario.snapshot());
        }
    }

    /** An invalid seed or selected policy must identify the pool and bad setting before the first bet arrives. */
    @ParameterizedTest(name = "{0} -> reject {2} in pool")
    @MethodSource("com.sporty.jackpot.Cases#invalidConfigurations")
    void rejectsBadPolicy(String name, JackpotConfig config, String parameter) {
        assertThatIllegalArgumentException().isThrownBy(config::toDomain)
                .withMessageContaining("pool").withMessageContaining(parameter);
    }

    /** A delivery for another pool must fail before changing this one, even if a caller misroutes it. */
    @Test
    void guardsPoolOwnership() {
        Jackpot pool = fixed("5", "100").toDomain();
        Bet other = bet("a", "elsewhere", "20");
        assertThatIllegalArgumentException().isThrownBy(() -> pool.contribute(other, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> pool.evaluate(other, decimal("0"), NOW));
        assertThat(pool.balance()).isEqualByComparingTo("1000");
    }

    /** Invalid Kafka fields cannot create a bet even when the event bypasses HTTP validation. */
    @ParameterizedTest(name = "{0} -> reject {1}")
    @MethodSource("invalidEvents")
    void rejectsBadEvent(String name, String parameter, String id, String user, String pool, String stake) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Bet(id, user, pool, decimal(stake)))
                .withMessageContaining(parameter);
    }

    private static Stream<Arguments> invalidEvents() {
        return Stream.of(
                arguments("null ID", "betId", null, "u", "j", "1"),
                arguments("blank ID", "betId", " ", "u", "j", "1"),
                arguments("missing owner", "userId", "a", null, "j", "1"),
                arguments("blank pool", "jackpotId", "a", "u", " ", "1"),
                arguments("oversize pool", "jackpotId", "a", "u", "j".repeat(129), "1"),
                arguments("missing stake", "betAmount", "a", "u", "j", null),
                arguments("zero stake", "betAmount", "a", "u", "j", "0"),
                arguments("overprecision", "betAmount", "a", "u", "j", "1.001"),
                arguments("overflow", "betAmount", "a", "u", "j", "10000000000000000"));
    }

    /** AC-08. Either serialized order must conserve both contributions without changing the other pool. */
    @ParameterizedTest(name = "first stake {0} -> snapshot {2}, final 1006")
    @MethodSource("orders")
    void bothContributionOrders(String first, String second, String firstSnapshot) {
        Jackpot pool = fixed("5", "100").toDomain();
        Jackpot other = fixed("5", "0").toDomain();
        Contribution a = pool.contribute(bet("a", "pool", first), NOW);
        Contribution b = pool.contribute(bet("b", "pool", second), NOW);
        assertThat(a.balanceAfter()).isEqualByComparingTo(firstSnapshot);
        assertThat(b.balanceAfter()).isEqualByComparingTo("1006");
        assertThat(pool.balance()).isEqualByComparingTo("1006");
        assertThat(other.balance()).isEqualByComparingTo("1000");
    }

    private static Stream<Arguments> orders() {
        return Stream.of(arguments("20", "100", "1001"), arguments("100", "20", "1005"));
    }

    /** AC-10. Two eligible bets share a pool at its limit. The first takes 2000, leaving zero odds for the second. */
    @Test
    void limitCanPayOnlyOnce() {
        Jackpot pool = new Jackpot("pool", decimal("1000"), decimal("1000"),
                new FixedContributionRateStrategy(decimal("100")),
                new LinearIncreasingRewardProbabilityStrategy(decimal("1000"), decimal("0"), decimal("2000")));
        Bet a = bet("a", "pool", "500");
        Bet b = bet("b", "pool", "500");
        pool.contribute(a, NOW);
        pool.contribute(b, NOW);
        assertThat(pool.evaluate(a, decimal("99"), NOW).reward().amount()).isEqualByComparingTo("2000");
        assertThat(pool.evaluate(b, decimal("0"), NOW).isWon()).isFalse();
        assertThat(pool.balance()).isEqualByComparingTo("1000");
    }

    /** A contribution racing a payout can fall on either side of the reset. No stake can be lost or counted twice. */
    @ParameterizedTest(name = "contribute before draw = {0} -> payout {1}, live {2}")
    @MethodSource("interleavings")
    void contributionAroundDraw(boolean before, String prize, String balance) {
        Jackpot pool = fixed("5", "100").toDomain();
        Bet a = bet("a", "pool", "20");
        Bet b = bet("b", "pool", "100");
        Contribution snapshot = pool.contribute(a, NOW);
        if (before) {
            pool.contribute(b, NOW);
        }
        Evaluation result = pool.evaluate(a, decimal("0"), NOW);
        if (!before) {
            pool.contribute(b, NOW);
        }
        assertThat(snapshot.balanceAfter()).isEqualByComparingTo("1001");
        assertThat(result.reward().amount()).isEqualByComparingTo(prize);
        assertThat(pool.balance()).isEqualByComparingTo(balance);
    }

    private static Stream<Arguments> interleavings() {
        return Stream.of(arguments(true, "1006", "1000"), arguments(false, "1001", "1005"));
    }
}
