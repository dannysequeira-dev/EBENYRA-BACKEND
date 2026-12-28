package com.ebenyra.tradingoperations.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.application.port.Publications;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.Lock;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** A lock set while a followed instruction is still on its way. */
class FollowedInstructionLockTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID PROFILE = UUID.randomUUID();
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID MARKET = UUID.randomUUID();

    private final InstructionStore store = mock(InstructionStore.class);
    private final Pricing pricing = mock(Pricing.class);
    private final Publications publications = mock(Publications.class);
    private final LockStore locks = mock(LockStore.class);
    private final FollowStore follows = mock(FollowStore.class);
    private final InstructionService service = new InstructionService(
            store,
            mock(InstructionFacts.class),
            pricing,
            publications,
            mock(MarketDefinitions.class),
            new Direct(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            new FollowGuard(locks, follows, mock(FamilyStore.class), (author, scopes) -> true),
            // No family is configured here, so the instruction stays as it was asked.
            mock(FamilyExpansion.class, call -> call.getArgument(1)),
            Profiles.anyIsRegistered());

    /** Runs the work at once; this service admits nothing under a recovery fence. */
    private static final class Direct implements UnitOfWork {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            throw new IllegalStateException("No recovery fence here");
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            throw new IllegalStateException("No recovery fence here");
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    }

    private static Instruction followed() {
        var change = new MarketChange(
                MARKET,
                1,
                MarketChange.Strategy.REFERENCE,
                List.of(new MarketChange.Odds("OUTCOME:OVER", "-110")),
                0L,
                null,
                null,
                "provider",
                NOW.minusSeconds(20),
                null,
                null,
                null);
        return Instruction.received(
                UUID.randomUUID(),
                "follow-key",
                PROFILE,
                Instruction.Type.FOLLOW_SOURCE,
                "trading-operations:follow",
                "synthetic",
                1L,
                List.of(change),
                NOW.minusSeconds(10),
                new Instruction.Publication(EVENT, 1L, List.of(), null));
    }

    private void open(Instruction instruction) {
        when(store.unsettled(200)).thenReturn(List.of(new InstructionStore.Open(SCOPE, instruction)));
        when(store.control(any(), any(), any())).thenReturn(new EventControl(instruction.id(), List.of()));
        var source = new FollowRule.Source(FollowRule.Kind.PROVIDER, "synthetic", "main", null, null, null);
        var rule = new FollowRule(
                PROFILE, EVENT, 1, true, source, List.of(), 1, "trader", "synthetic", NOW.plusSeconds(600), NOW);
        when(follows.rule(SCOPE, PROFILE, EVENT)).thenReturn(Optional.of(rule));
        when(follows.origin(instruction.id()))
                .thenReturn(Optional.of(new FollowOrigin(PROFILE, EVENT, 1, NOW.minusSeconds(20), null, Map.of())));
        when(locks.latest(SCOPE, PROFILE, MARKET))
                .thenReturn(Optional.of(
                        new Lock(PROFILE, EVENT, MARKET, 1, true, NOW.plusSeconds(600), "trader", "news", NOW)));
        when(store.decide(any(), any(), any())).thenReturn(true);
        when(store.settle(any(), any(), any())).thenReturn(true);
    }

    @Test
    void aLockedMarketIsNotPricedForAWaitingInstruction() {
        open(followed());

        service.resume();

        verify(pricing, never()).calculate(any(), any());
        verify(store).decide(eq(SCOPE), argThat(decided -> "LOCKED".equals(decided.refusalCode())), any());
    }

    @Test
    void aRetryAfterAnUnansweredPublicationWithdrawsItInsteadOfSendingItAgain() {
        Instruction pending = followed().calculated(UUID.randomUUID(), List.of(), NOW);
        open(pending);
        when(follows.sent(pending.id())).thenReturn(true);
        when(publications.withdraw(any(), any())).thenReturn(new Publications.Outcome.Refused("WITHDRAWN"));

        service.resume();

        verify(publications, never()).publish(any(), any());
        verify(store).settle(eq(SCOPE), argThat(settled -> "LOCKED".equals(settled.refusalCode())), any());
    }
}
