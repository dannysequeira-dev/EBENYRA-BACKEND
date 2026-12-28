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
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.RecalculationReads;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import java.time.Instant;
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
    private static final Instant QUOTED = APPLIED.minusSeconds(5);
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

    /** A typed main line and a derived one, calculated under policy 1 and version 1 of the model. */
    private void offered(long policyInForce, int coveringVersion, Instant configured) {
        when(families.targets(0, 10)).thenReturn(List.of(new FamilyStore.Target(SCOPE, PROFILE, EVENT)));
        Instruction applied = mock(Instruction.class);
        when(applied.receivedAt()).thenReturn(APPLIED);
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
                1,
                true,
                1,
                0,
                "1",
                null,
                null,
                MODEL,
                "trader",
                "test",
                configured);
        when(families.latest(SCOPE, PROFILE, EVENT, TEMPLATE, "REGULATION", "")).thenReturn(Optional.of(config));
        var selections = List.of(new MarketChange.Odds("OUTCOME:OVER", "-110"));
        when(reads.price(SCOPE, PROFILE, MAIN))
                .thenReturn(Optional.of(new RecalculationReads.Price(
                        4, "MANUAL", null, null, 1, 1, QUOTED, "trader", false, selections)));
        when(reads.price(SCOPE, PROFILE, LINE))
                .thenReturn(Optional.of(
                        new RecalculationReads.Price(4, "DERIVED", MODEL, 1, 1, 1, QUOTED, null, true, selections)));
        when(reads.policyVersion(SCOPE)).thenReturn(policyInForce);
        when(reads.board(SCOPE, EVENT)).thenReturn(new RecalculationReads.Board(7, 1));
        when(reads.covering(SCOPE, MODEL, 1)).thenReturn(Optional.of(coveringVersion));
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
        offered(1, 1, APPLIED.minusSeconds(60));

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aTypedMainLineIsNotStatedAgainUnderAnotherPolicy() {
        offered(2, 1, APPLIED.minusSeconds(60));

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void aNewModelVersionOrConfigurationRecalculatesToo() {
        offered(1, 2, APPLIED.minusSeconds(60));

        var command = recalculated();

        assertThat(command.type()).isEqualTo(Instruction.Type.RECALCULATION);
        assertThat(command.publication().expectedBoardRevision()).isEqualTo(7);
        assertThat(command.markets()).singleElement().satisfies(change -> {
            assertThat(change.marketId()).isEqualTo(MAIN);
            assertThat(change.strategy()).isEqualTo(MarketChange.Strategy.CARRIED);
            assertThat(change.expectedVersion()).isEqualTo(4);
            assertThat(change.quotedAt()).isNull();
        });
    }

    @Test
    void aConfigurationChangedSinceTheLastPublicationRecalculates() {
        offered(1, 1, APPLIED.plusSeconds(1));
        assertThat(recalculated().markets()).hasSize(1);
    }

    @Test
    void anAuthorWhoMayNoLongerPublishStopsIt() {
        offered(1, 2, APPLIED.minusSeconds(60));
        authorized = false;

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }

    @Test
    void theSameChangeIsAskedForOnce() {
        offered(1, 2, APPLIED.minusSeconds(60));
        when(store.byKey(any(), any())).thenReturn(Optional.of(mock(Instruction.class)));

        service.recalculate();

        verify(instructions, never()).recalculate(any());
    }
}
