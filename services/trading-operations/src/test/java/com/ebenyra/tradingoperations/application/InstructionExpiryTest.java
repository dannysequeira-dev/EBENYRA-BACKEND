package com.ebenyra.tradingoperations.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** An instruction that was to be published and never got its price. */
class InstructionExpiryTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());

    private final InstructionStore store = mock(InstructionStore.class);
    private final Pricing pricing = mock(Pricing.class);
    private final Publications publications = mock(Publications.class);
    private final InstructionService service = new InstructionService(
            store,
            mock(InstructionFacts.class),
            pricing,
            publications,
            mock(MarketDefinitions.class),
            new Direct(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            new FollowGuard(
                    mock(LockStore.class), mock(FollowStore.class), mock(FamilyStore.class), (author, scopes) -> true),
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

    private static Instruction received(long secondsAgo) {
        var change = new MarketChange(
                UUID.randomUUID(),
                1,
                MarketChange.Strategy.MANUAL,
                List.of(new MarketChange.Odds("OUTCOME:OVER", "-110")),
                0L,
                null,
                null,
                "trader",
                null,
                null,
                null,
                null);
        return Instruction.received(
                UUID.randomUUID(),
                "key",
                UUID.randomUUID(),
                Instruction.Type.SET_MARKET_PRICES,
                "operations",
                "synthetic",
                1L,
                List.of(change),
                NOW.minusSeconds(secondsAgo),
                new Instruction.Publication(UUID.randomUUID(), 1L, List.of(), null));
    }

    private void open(Instruction instruction) {
        when(store.unsettled(200)).thenReturn(List.of(new InstructionStore.Open(SCOPE, instruction)));
        when(store.control(any(), any(), any())).thenReturn(new EventControl(instruction.id(), List.of()));
    }

    @Test
    void anOldOneIsEndedWithoutAskingForAPrice() {
        open(received(301));
        when(store.decide(any(), any(), any())).thenReturn(true);

        service.resume();

        verify(pricing, never()).calculate(any(), any());
        verify(publications, never()).publish(any(), any());
    }

    @Test
    void aPriceThatArrivesAfterTheExpiryIsNotPublished() {
        Instruction young = received(10);
        open(young);
        when(pricing.calculate(any(), any())).thenReturn(new Pricing.Outcome.Calculated(UUID.randomUUID(), List.of()));
        when(store.decide(any(), any(), any())).thenReturn(false);
        when(store.byId(SCOPE, young.id())).thenReturn(Optional.of(young.rejected("EXPIRED_UNPRICED", NOW)));

        service.resume();

        verify(publications, never()).publish(any(), any());
    }

    @Test
    void anExpiryThatComesTooLateLeavesThePriceToBePublished() {
        Instruction old = received(301);
        open(old);
        when(store.decide(any(), any(), any())).thenReturn(false);
        when(store.byId(SCOPE, old.id())).thenReturn(Optional.of(old.calculated(UUID.randomUUID(), List.of(), NOW)));
        when(publications.publish(any(), any())).thenReturn(new Publications.Outcome.Published());
        when(store.settle(any(), any(), any())).thenReturn(true);

        service.resume();

        assertThat(old.state()).isEqualTo(Instruction.State.RECEIVED);
        verify(publications).publish(any(), any());
    }
}
