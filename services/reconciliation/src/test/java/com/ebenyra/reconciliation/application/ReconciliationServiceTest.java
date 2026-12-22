package com.ebenyra.reconciliation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import com.ebenyra.reconciliation.domain.Obligations;
import com.ebenyra.reconciliation.domain.OpenOperations;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import com.ebenyra.reconciliation.domain.WalletHolds;
import com.ebenyra.reconciliation.domain.WalletReading;
import com.ebenyra.reconciliation.domain.WalletSnapshot;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The rules that protect a correct wallet from a freeze and a run from a false pass. */
class ReconciliationServiceTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID WALLET = UUID.randomUUID();

    private static final UnitOfWork INLINE = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            return work.apply(new AdmittedContext(0, "-", "OPEN"));
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    };

    private final WalletSource wallets = mock(WalletSource.class);
    private final LedgerSource ledger = mock(LedgerSource.class);
    private final InFlightOperations operations = mock(InFlightOperations.class);
    private final WalletFreeze freezer = mock(WalletFreeze.class);
    private final ReconciliationRuns runs = mock(ReconciliationRuns.class);
    private final ReconciliationService service = new ReconciliationService(
            wallets,
            ledger,
            operations,
            freezer,
            runs,
            mock(ReconciliationEvents.class),
            mock(ReconciliationMetrics.class),
            INLINE,
            1,
            3,
            Duration.ZERO);

    @BeforeEach
    void oneWalletWithNoHistory() {
        when(wallets.walletIds(SCOPE)).thenReturn(List.of(WALLET));
        when(ledger.journals(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(List.of());
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(), Set.of()));
        when(operations.obligations(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(new Obligations(List.of(), Set.of()));
        when(wallets.holds(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(new WalletHolds(1, List.of()));
        when(wallets.version(SCOPE, WALLET)).thenReturn(1L);
        when(runs.find(eq(SCOPE), any()))
                .thenReturn(Optional.of(new ReconciliationRun(
                        UUID.randomUUID(), RunStatus.RUNNING, 0, 0, 0, 0, 0, 0, Instant.EPOCH, null)));
    }

    /** A balance that no movement and no journal explains reads as drift. */
    private static WalletReading reading(String available) {
        return new WalletReading.Stable(new WalletSnapshot(
                CurrencyUnit.XTS,
                Money.parse(available, CurrencyUnit.XTS),
                Money.zero(CurrencyUnit.XTS),
                1,
                List.of()));
    }

    private void assertFinished(RunStatus status, RunTotals totals) {
        service.run(SCOPE, "operator");
        ArgumentCaptor<RunTotals> recorded = ArgumentCaptor.forClass(RunTotals.class);
        verify(runs).finish(any(), eq(status), recorded.capture());
        assertThat(recorded.getValue()).isEqualTo(totals);
    }

    @Test
    void confirmedDriftIsRecordedBeforeTheWalletIsFrozen() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("5.00"));

        assertFinished(RunStatus.DISCREPANCIES, new RunTotals(0, 0, 0, 1, 0));

        var order = inOrder(runs, freezer);
        order.verify(runs).recordFinding(any(), eq(SCOPE), eq(WALLET), any());
        order.verify(freezer).freeze(eq(SCOPE), eq(WALLET), any());
        order.verify(runs).markFrozen(any(), eq(WALLET));
    }

    @Test
    void aFailedFreezeFailsTheRunAndCountsNothingAsDiscrepant() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("5.00"));
        doThrow(new IllegalStateException("unreachable")).when(freezer).freeze(any(), any(), any());

        assertFinished(RunStatus.FAILED, new RunTotals(0, 0, 0, 0, 0));

        verify(runs, never()).markFrozen(any(), any());
    }

    @Test
    void driftThatDoesNotReproduceRecordsAndFreezesNothing() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("5.00"), reading("0.00"));

        assertFinished(RunStatus.INCONCLUSIVE, new RunTotals(0, 0, 1, 0, 0));

        verifyNoInteractions(freezer);
        verify(runs, never()).recordFinding(any(), any(), any(), any());
    }

    @Test
    void aWalletThatKeepsChangingIsNeverComparedOrFrozen() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(new WalletReading.Torn(CurrencyUnit.XTS));

        assertFinished(RunStatus.INCONCLUSIVE, new RunTotals(0, 0, 1, 0, 0));

        verify(ledger, never()).journals(any(), any(), any());
        verifyNoInteractions(freezer);
    }

    @Test
    void aVersionThatMovesDuringTheReadingDiscardsIt() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("5.00"));
        when(wallets.version(SCOPE, WALLET)).thenReturn(2L);

        assertFinished(RunStatus.INCONCLUSIVE, new RunTotals(0, 0, 1, 0, 0));

        verifyNoInteractions(freezer);
    }

    @Test
    void holdsOfAnotherVersionDiscardTheReading() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("0.00"));
        when(wallets.holds(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(new WalletHolds(2, List.of()));

        assertFinished(RunStatus.INCONCLUSIVE, new RunTotals(0, 0, 1, 0, 0));

        verifyNoInteractions(freezer);
    }

    @Test
    void blockedWorkWithNothingToContradictItNeverPasses() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("0.00"));
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(), Set.of(UUID.randomUUID())));

        assertFinished(RunStatus.INCONCLUSIVE, new RunTotals(0, 1, 0, 0, 0));

        verifyNoInteractions(freezer);
    }

    @Test
    void theLedgerAccountsAreListedBeforeTheWalletsAndTheVersionIsReadLast() {
        when(wallets.read(SCOPE, WALLET)).thenReturn(reading("0.00"));

        assertFinished(RunStatus.PASSED, new RunTotals(1, 0, 0, 0, 0));

        var order = inOrder(ledger, wallets, operations);
        order.verify(ledger).accounts(SCOPE);
        order.verify(wallets).walletIds(SCOPE);
        order.verify(wallets).read(SCOPE, WALLET);
        order.verify(ledger).journals(SCOPE, WALLET, CurrencyUnit.XTS);
        order.verify(operations).open(SCOPE, WALLET);
        order.verify(operations).obligations(SCOPE, WALLET, CurrencyUnit.XTS);
        order.verify(wallets).version(SCOPE, WALLET);
    }
}
