package com.ebenyra.tradingoperations.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.RecalculationReads;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Priced;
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
import org.mockito.ArgumentCaptor;

/** What makes the families of an event be calculated again, and what does not. */
class FamilyRecalculationServiceTest {

    private static final Instant APPLIED = Instant.parse("2026-12-27T12:00:00Z");
    private static final Instant VALID_UNTIL = APPLIED.plusSeconds(60);
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID PROFILE = UUID.randomUUID();
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID TEMPLATE = UUID.randomUUID();
    private static final UUID MAIN = UUID.randomUUID();
    private static final UUID LINE = UUID.randomUUID();
    private static final UUID MODEL = UUID.randomUUID();

    private final InstructionService instructions = mock(InstructionService.class);
    private final InstructionStore store = mock(InstructionStore.class);
    private final FamilyStore families = mock(FamilyStore.class);
    private final RecalculationReads reads = mock(RecalculationReads.class);
    private final MarketDefinitions definitions = mock(MarketDefinitions.class);
    private boolean authorized = true;

    private final FamilyRecalculationService service = new FamilyRecalculationService(
            instructions,
            store,
            families,
            reads,
            definitions,
            mock(SuspensionStore.class),
            new Direct(),
            new FollowGuard(mock(LockStore.class), mock(FollowStore.class), mock(FamilyStore.class), (who, on) -> true),
            Clock.fixed(APPLIED.plusSeconds(10), ZoneOffset.UTC),
            (author, scopes) -> authorized,
            10);

    /** Runs the work at once. */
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

    /** A typed main line and a derived one, published under policy 1 and version 1 of the model. */
    private void offered(long policyInForce, int coveringVersion, long configured) {
        when(families.targets(0, 10)).thenReturn(List.of(new FamilyStore.Target(SCOPE, PROFILE, EVENT)));
        Instruction applied = mock(Instruction.class);
        when(applied.prices()).thenReturn(List.of(priced(MAIN, null), priced(LINE, MODEL)));
        when(applied.publication())
                .thenReturn(new Instruction.Publication(
                        EVENT,
                        7L,
                        List.of(),
                        null,
                        List.of(),
                        List.of(new Instruction.FamilyUsed(TEMPLATE, "REGULATION", "", 1, "trader"))));
        when(store.lastApplied(SCOPE, PROFILE, EVENT)).thenReturn(Optional.of(applied));
        when(store.control(SCOPE, PROFILE, EVENT)).thenReturn(new EventControl(null, List.of(MAIN, LINE)));
        when(definitions.find(SCOPE, MAIN)).thenReturn(Optional.of(definition("2.5")));
        when(definitions.find(SCOPE, LINE)).thenReturn(Optional.of(definition("3.5")));
        var config = new FamilyConfig(
                PROFILE,
                EVENT,
                TEMPLATE,
                "REGULATION",
                "",
                configured,
                true,
                1,
                0,
                "1",
                null,
                null,
                MODEL,
                "trader",
                "test",
                APPLIED);
        when(families.latest(SCOPE, PROFILE, EVENT, TEMPLATE, "REGULATION", "")).thenReturn(Optional.of(config));
        held(MAIN, 4, "MANUAL", null, false, VALID_UNTIL);
        held(LINE, 4, "DERIVED", MODEL, true, VALID_UNTIL);
        when(reads.policyVersion(SCOPE)).thenReturn(policyInForce);
        when(reads.board(SCOPE, EVENT)).thenReturn(new RecalculationReads.Board(7, 1));
        when(reads.covering(SCOPE, MODEL, 1)).thenReturn(Optional.of(coveringVersion));
    }

    private void held(UUID market, long version, String strategy, UUID model, boolean derived, Instant validUntil) {
        when(reads.price(SCOPE, PROFILE, market))
                .thenReturn(Optional.of(new RecalculationReads.Price(
                        version,
                        strategy,
                        model,
                        model == null ? null : 1,
                        1,
                        1,
                        validUntil,
                        derived,
                        List.of(new MarketChange.Odds("OUTCOME:OVER", "-110")))));
    }

    private static Priced priced(UUID market, UUID model) {
        return new Priced(
                market, 4, "1.0476", 1, "ladder", model, model == null ? null : 1, null, null, null, null, List.of());
    }

    private static MarketDefinition definition(String line) {
        return new MarketDefinition(EVENT, TEMPLATE, "REGULATION", Map.of("line", line), "DEFINED", 1);
    }

    private InstructionService.Command recalculated() {
        service.recalculate();
        var command = ArgumentCaptor.forClass(InstructionService.Command.class);
        verify(instructions).recalculate(command.capture());
        return command.getValue();
    }

    @Test
    void nothingIsDoneWhileWhatAFamilyRestsOnStands() {
        offered(1, 1, 1);

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aTypedMainLineIsNotStatedAgainUnderAnotherPolicy() {
        offered(2, 1, 1);

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aNewModelVersionOrConfigurationRecalculatesToo() {
        offered(1, 2, 1);

        var command = recalculated();

        assertThat(command.type()).isEqualTo(Instruction.Type.RECALCULATION);
        assertThat(command.publication().expectedBoardRevision()).isEqualTo(7);
        assertThat(command.markets()).singleElement().satisfies(change -> {
            assertThat(change.marketId()).isEqualTo(MAIN);
            assertThat(change.strategy()).isEqualTo(MarketChange.Strategy.CARRIED);
            assertThat(change.expectedVersion()).isEqualTo(4);
            assertThat(change.quotedAt()).isNull();
            assertThat(change.selections())
                    .extracting(MarketChange.Odds::american)
                    .containsOnlyNulls();
        });
    }

    @Test
    void aConfigurationChangedSinceTheLastPublicationRecalculates() {
        offered(1, 1, 2);
        assertThat(recalculated().markets()).hasSize(1);
    }

    @Test
    void anAuthorWhoMayNoLongerPublishStopsIt() {
        offered(1, 2, 1);
        authorized = false;

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void theSameChangeIsAskedForOnce() {
        offered(1, 2, 1);
        when(store.byKey(any(), any())).thenReturn(Optional.of(mock(Instruction.class)));

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aPriceThatWasNeverPublishedIsNotPublished() {
        offered(1, 2, 1);
        held(MAIN, 5, "MANUAL", null, false, VALID_UNTIL);

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aLapsedPriceIsNotBroughtBack() {
        offered(1, 2, 1);
        held(MAIN, 4, "MANUAL", null, false, APPLIED);

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aFamilyWhoseEveryLineWasRefusedIsAskedForOnceThoughItsBoardMovesOn() {
        offered(1, 1, 1);
        Instruction published = store.lastApplied(SCOPE, PROFILE, EVENT).orElseThrow();
        when(published.prices()).thenReturn(List.of(priced(MAIN, null)));
        held(LINE, 3, "DERIVED", MODEL, true, APPLIED);
        String key = recalculated().idempotencyKey();
        answered(key, Instruction.State.APPLIED);
        when(reads.board(SCOPE, EVENT)).thenReturn(new RecalculationReads.Board(8, 1));

        service.recalculate();

        verify(instructions, times(1)).recalculate(any());
    }

    @Test
    void aRefusedAttemptIsMadeAgainOnlyTwice() {
        offered(1, 2, 1);
        String key = recalculated().idempotencyKey();
        String base = key.substring(0, key.length() - 2);
        for (int attempt = 1; attempt <= 3; attempt++) {
            answered(base + "-" + attempt, Instruction.State.FAILED);
        }

        service.recalculate();

        verify(instructions, times(1)).recalculate(any());
    }

    /** A book that may not publish is asked again later, and its refusals use up none of the three attempts. */
    @Test
    void aBlockedBookIsAskedAgainAndUsesNoAttempt() {
        offered(1, 2, 1);
        String key = recalculated().idempotencyKey();
        String base = key.substring(0, key.length() - 2);
        for (int number = 1; number <= 5; number++) {
            blocked(base + "-" + number, APPLIED.minusSeconds(3600));
        }

        service.recalculate();

        var command = ArgumentCaptor.forClass(InstructionService.Command.class);
        verify(instructions, times(2)).recalculate(command.capture());
        assertThat(command.getValue().idempotencyKey()).isEqualTo(base + "-6");
    }

    @Test
    void aBlockedBookIsNotAskedAtEveryPass() {
        offered(1, 2, 1);
        String key = recalculated().idempotencyKey();
        blocked(key, APPLIED);

        service.recalculate();

        verify(instructions, times(1)).recalculate(any());
    }

    private void blocked(String key, Instant decided) {
        Instruction asked = mock(Instruction.class);
        when(asked.state()).thenReturn(Instruction.State.FAILED);
        when(asked.refusalCode()).thenReturn("BOOK_BLOCKED");
        when(asked.decidedAt()).thenReturn(decided);
        when(store.byKey(SCOPE, key)).thenReturn(Optional.of(asked));
    }

    private void answered(String key, Instruction.State state) {
        Instruction asked = mock(Instruction.class);
        when(asked.state()).thenReturn(state);
        when(store.byKey(SCOPE, key)).thenReturn(Optional.of(asked));
    }

    @Test
    void theFirstModelVersionThatCoversAFamilyRecalculatesIt() {
        offered(1, 1, 1);
        Instruction applied = store.lastApplied(SCOPE, PROFILE, EVENT).orElseThrow();
        when(applied.prices()).thenReturn(List.of(priced(MAIN, null)));

        assertThat(recalculated().markets()).hasSize(1);
    }

    @Test
    void theSameChangeHasTheSameKeyWhateverItsCalculationsWrote() {
        offered(1, 2, 1);
        String first = recalculated().idempotencyKey();
        // An attempt that the publication owner refused has written new versions of the derived line.
        held(LINE, 9, "DERIVED", MODEL, true, VALID_UNTIL);

        service.recalculate();

        var command = ArgumentCaptor.forClass(InstructionService.Command.class);
        verify(instructions, times(2)).recalculate(command.capture());
        assertThat(command.getValue().idempotencyKey()).isEqualTo(first);
    }
}
