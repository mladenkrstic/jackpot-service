package com.sporty.jackpot;

import com.sporty.jackpot.application.ContributionResult;
import com.sporty.jackpot.application.DrawSource;
import com.sporty.jackpot.application.JackpotService;
import com.sporty.jackpot.domain.*;
import com.sporty.jackpot.persistence.JackpotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.sporty.jackpot.Cases.*;
import static com.sporty.jackpot.application.ContributionResult.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises commit, rollback, lock and decision ordering with a real transaction template and scripted storage. */
class JackpotServiceTest {
    private final JackpotStore store = mock(JackpotStore.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final DrawSource draws = mock(DrawSource.class);
    private final JackpotService service = new JackpotService(store, new TransactionTemplate(manager), draws,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    private final Bet original = bet("same", "classic", "20");

    JackpotServiceTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    /** AC-02. A wins the combined pool, replays its prize and leaves B eligible at the reset balance. */
    @Test
    void livePrizeAndResetEligibility() {
        Jackpot pool = fixed("5", "100").toDomain();
        Bet a = bet("a", "pool", "20");
        Bet b = bet("b", "pool", "100");
        when(store.lock("pool")).thenReturn(Optional.of(pool));
        when(draws.next()).thenReturn(decimal("42"));

        assertThat(service.contribute(a)).isEqualTo(APPLIED);
        assertThat(service.contribute(b)).isEqualTo(APPLIED);
        verify(store).insert(new Contribution(a, decimal("1.00"), decimal("1001.00"), Instant.EPOCH));
        verifyNoInteractions(draws);
        when(store.contributingBet("a")).thenReturn(Optional.of(a));
        when(store.contributingBet("b")).thenReturn(Optional.of(b));
        Evaluation won = service.evaluate("a").orElseThrow();
        assertThat(won.reward().amount()).isEqualByComparingTo("1006");
        when(store.decision(a)).thenReturn(Optional.of(won));
        assertThat(service.evaluate("a")).contains(won);
        verify(store).updateBalance("pool", decimal("1000"));
        assertThat(service.evaluate("b").orElseThrow().reward().amount()).isEqualByComparingTo("1000");
        verify(draws, times(2)).next();
    }

    /** AC-05. A pending call draws nothing. Commit one delivery, replay a different scale, then decide only once. */
    @Test
    void pendingThenRedelivery() {
        Bet bet = bet("a", "pool", "20");
        when(store.lock("pool")).thenReturn(Optional.of(fixed("5", "1").toDomain()));
        assertThat(service.evaluate("a")).isEmpty();
        verifyNoInteractions(draws);
        assertThat(service.contribute(bet)).isEqualTo(APPLIED);
        when(store.contributingBet("a")).thenReturn(Optional.of(bet));
        assertThat(service.contribute(bet("a", "pool", "20.00"))).isEqualTo(DUPLICATE);
        verify(store).insert(bet);
        verify(store).insert(any(Contribution.class));
        verify(store).updateBalance("pool", decimal("1001.00"));
        verifyNoInteractions(draws);
        when(draws.next()).thenReturn(decimal("42"));
        Evaluation loss = service.evaluate("a").orElseThrow();
        assertThat(loss.isWon()).isFalse();
        verify(store).insert(loss);
        verify(draws).next();
    }

    /** AC-05. Mutating just one identity field or the stake must leave the first record and both pools alone. */
    @ParameterizedTest(name = "{0} -> conflict, no writes")
    @MethodSource("com.sporty.jackpot.Cases#conflicts")
    void fieldConflict(String name, Bet changed) {
        when(store.contributingBet("same")).thenReturn(Optional.of(original));
        assertThat(service.contribute(changed)).isEqualTo(CONFLICT);
        verify(store, never()).insert(any(Bet.class));
        verify(store, never()).updateBalance(any(), any());
    }

    /**
     * AC-06 and AC-01. Simulate the second lock holder seeing the first committed decision.
     * Both wins and losses must bypass the draw on replay, including the reset and prize writes.
     */
    @ParameterizedTest(name = "chance {0}% with draw 42 -> one decision and identical replay")
    @ValueSource(strings = {"1", "100"})
    void checksUnderLockBeforeDrawing(String chance) {
        Bet a = bet("a", "pool", "20");
        Jackpot pool = fixed("5", chance).toDomain();
        pool.contribute(a, Instant.EPOCH);
        when(store.contributingBet("a")).thenReturn(Optional.of(a));
        when(store.lock("pool")).thenReturn(Optional.of(pool));
        when(draws.next()).thenReturn(decimal("42"));
        Evaluation decision = service.evaluate("a").orElseThrow();
        when(store.decision(a)).thenReturn(Optional.of(decision));
        assertThat(service.evaluate("a")).contains(decision);

        InOrder order = inOrder(store, draws, manager);
        order.verify(store).lock("pool");
        order.verify(store).decision(a);
        order.verify(draws).next();
        order.verify(store).insert(decision);
        order.verify(manager).commit(any());
        order.verify(store).lock("pool");
        order.verify(store).decision(a);
        verify(draws).next();
        verify(store).insert(decision);
        int wins = chance.equals("100") ? 1 : 0;
        assertThat(decision.isWon()).isEqualTo(wins == 1);
        verify(store, times(wins)).insert(any(Reward.class));
        verify(store, times(wins)).updateBalance("pool", decimal("1000"));
    }

    /** AC-07. An unknown pool cannot acquire a record or become eligible through a later evaluation request. */
    @Test
    void unknownJackpot() {
        assertThat(service.contribute(original)).isEqualTo(UNKNOWN_JACKPOT);
        assertThat(service.evaluate("same")).isEmpty();
        verify(store, never()).insert(any(Bet.class));
        verify(store, never()).updateBalance(any(), any());
        verifyNoInteractions(draws);
    }

    /** Simulate a competing insert. Classification must read the committed owner only after rolling back. */
    @ParameterizedTest(name = "competing owner {0} -> classify after rollback")
    @ValueSource(strings = {"user-1", "other"})
    void uniqueKeyRace(String owner) {
        Bet incoming = new Bet("same", owner, "classic", decimal("20.00"));
        when(store.lock("classic")).thenReturn(Optional.of(fixed("5", "1").toDomain()));
        when(store.contributingBet("same")).thenReturn(Optional.empty()).thenReturn(Optional.of(original));
        doThrow(new DuplicateKeyException("lost insert")).when(store).insert(incoming);
        ContributionResult result = service.contribute(incoming);
        assertThat(result).isEqualTo(owner.equals("user-1") ? DUPLICATE : CONFLICT);
        InOrder order = inOrder(manager, store);
        order.verify(store).insert(incoming);
        order.verify(manager).rollback(any());
        order.verify(store).contributingBet("same");
        verify(store, never()).updateBalance(any(), any());
    }

    /** Fail the last write of each operation, require rollback, then retry from the original balance and commit once. */
    @ParameterizedTest(name = "{0} -> rollback then one successful commit")
    @ValueSource(strings = {"contribute", "evaluate"})
    void rollsBackAndRetries(String operation) {
        Bet bet = bet("a", "pool", "20");
        when(store.lock("pool")).thenAnswer(call -> Optional.of(fixed("5", "100").toDomain()));
        when(draws.next()).thenReturn(decimal("1"));
        doThrow(new DataAccessResourceFailureException("write failed")).doNothing()
                .when(store).updateBalance(eq("pool"), any());
        if (operation.equals("contribute")) {
            assertThatThrownBy(() -> service.contribute(bet)).isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(service.contribute(bet)).isEqualTo(APPLIED);
            verify(store, times(2)).updateBalance("pool", decimal("1001.00"));
        } else {
            when(store.contributingBet("a")).thenReturn(Optional.of(bet));
            assertThatThrownBy(() -> service.evaluate("a")).isInstanceOf(DataAccessResourceFailureException.class);
            assertThat(service.evaluate("a").orElseThrow().reward().amount()).isEqualByComparingTo("1000");
        }
        InOrder order = inOrder(manager);
        order.verify(manager).rollback(any());
        order.verify(manager).commit(any());
    }
}
