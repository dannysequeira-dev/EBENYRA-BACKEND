package com.ebenyra.reconciliation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.application.port.RecoveryControlEvidence;
import com.ebenyra.reconciliation.application.port.RecoverySources;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import com.ebenyra.reconciliation.domain.Obligations;
import com.ebenyra.reconciliation.domain.OpenOperations;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import com.ebenyra.reconciliation.domain.WalletEvidence;
import com.ebenyra.reconciliation.domain.WalletHolds;
import com.ebenyra.reconciliation.domain.WalletReading;
import com.ebenyra.reconciliation.domain.WalletSnapshot;
import java.nio.charset.StandardCharsets;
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

/** A recovery run states its evidence, never passes on missing evidence and re-freezes a lost freeze. */
class RecoveryRunServiceTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID WALLET = UUID.randomUUID();
    private static final UUID INCIDENT = UUID.randomUUID();
    private static final long EPOCH = 6;
    private static final long TICKET = 7;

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
            return work.apply(new AdmittedContext(EPOCH, INCIDENT.toString(), "RECONCILING"));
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
    private final RecoverySources sources = mock(RecoverySources.class);
    private final RecoveryControlEvidence control = mock(RecoveryControlEvidence.class);
    private final AdmissionGate epochs = mock(AdmissionGate.class);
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
            2,
            Duration.ZERO,
            sources,
            control,
            epochs);

    @BeforeEach
    void oneWalletThatAgreesEverywhere() {
        when(epochs.currentEpoch()).thenReturn(EPOCH);
        when(wallets.walletIds(SCOPE)).thenReturn(List.of(WALLET));
        when(wallets.read(SCOPE, WALLET))
                .thenReturn(new WalletReading.Stable(new WalletSnapshot(
                        CurrencyUnit.XTS, Money.zero(CurrencyUnit.XTS), Money.zero(CurrencyUnit.XTS), 1, List.of())));
        when(wallets.holds(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(new WalletHolds(1, List.of()));
        when(wallets.version(SCOPE, WALLET)).thenReturn(1L);
        when(ledger.journals(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(List.of());
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(), Set.of()));
        when(operations.obligations(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(new Obligations(List.of(), Set.of()));
        when(sources.recordedOperations(SCOPE, WALLET)).thenReturn(List.of());
        when(sources.walletEvidence(SCOPE, WALLET)).thenReturn(new WalletEvidence(1, "ACTIVE", 0, List.of()));
        when(sources.journalFacts(SCOPE, WALLET, CurrencyUnit.XTS)).thenReturn(List.of());
        when(control.submit(eq(INCIDENT), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        when(control.ticket(INCIDENT, SCOPE)).thenReturn(new RecoveryControlEvidence.Ticket(true, TICKET, "ISSUED"));
        when(runs.find(eq(SCOPE), any()))
                .thenReturn(Optional.of(new ReconciliationRun(
                        UUID.randomUUID(), RunStatus.RUNNING, 0, 0, 0, 0, 0, 0, Instant.EPOCH, null)));
    }

    @Test
    void aCleanRunPassesWithTheDigestOfItsEvidenceAndHandsItToTheControlPlane() {
        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 3);

        verify(runs).startRecovery(any(), eq(SCOPE), eq("operator"), eq(INCIDENT), eq(EPOCH), eq(3L));
        ArgumentCaptor<String> digest = ArgumentCaptor.forClass(String.class);
        verify(runs).finishRecovery(any(), eq(RunStatus.PASSED), any(), eq(0), eq(TICKET), digest.capture());
        assertThat(digest.getValue()).isEqualTo(result.evidenceDigest());
        ArgumentCaptor<byte[]> statement = ArgumentCaptor.forClass(byte[].class);
        verify(control).submit(eq(INCIDENT), statement.capture());
        assertThat(new String(statement.getValue(), StandardCharsets.UTF_8))
                .startsWith("ebenyra-recovery-run/3\nincident=" + INCIDENT + "\nepoch=6\n")
                .contains("checkpoint-sequence=3\nstatus=PASSED\nrun-digest=" + digest.getValue() + "\n"
                        + "run-sequence=7\nconsistent=1\nin-flight=0\nuncertain=0\ninconclusive=0\n"
                        + "discrepant=0\norphans=0\nfinding-count=0\n");
        assertThat(result.evidenceKept()).isTrue();
    }

    @Test
    void theTicketIsAskedAfterTheRunStartsAndBeforeItReadsAnything() {
        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        var order = org.mockito.Mockito.inOrder(runs, control, sources, wallets);
        order.verify(runs).startRecovery(any(), eq(SCOPE), eq("operator"), eq(INCIDENT), eq(EPOCH), eq(0L));
        order.verify(control).ticket(INCIDENT, SCOPE);
        order.verify(sources).recordedWallets(SCOPE);
        order.verify(wallets).walletIds(SCOPE);
        order.verify(control).submit(eq(INCIDENT), any());
    }

    @Test
    void aRunThatCouldNotGetATicketIsFailedReadsNothingAndStatesNothing() {
        for (RecoveryControlEvidence.Ticket none : List.of(
                new RecoveryControlEvidence.Ticket(false, 0, "UNREACHABLE"),
                new RecoveryControlEvidence.Ticket(false, 0, "REFUSED_409"))) {
            org.mockito.Mockito.clearInvocations(runs, control, sources, wallets);
            when(control.ticket(INCIDENT, SCOPE)).thenReturn(none);

            var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

            verify(runs)
                    .finishRecovery(
                            any(), eq(RunStatus.FAILED), any(), eq(0), eq(0L), org.mockito.ArgumentMatchers.isNull());
            verify(runs, never()).finishRecovery(any(), eq(RunStatus.PASSED), any(), anyInt(), anyLong(), any());
            verify(control, never()).submit(any(), any());
            verify(sources, never()).recordedWallets(any());
            verify(wallets, never()).walletIds(any());
            assertThat(result.evidenceKept()).isFalse();
            assertThat(result.evidenceReceipt()).isEqualTo("NO_TICKET");
            assertThat(result.evidenceDigest()).isNull();
        }
    }

    @Test
    void aSecondRecoveryRunOfTheSameIncidentAndScopeIsRefusedBeforeItAsksForATicket() {
        doThrow(Problem.conflict("RECOVERY_RUN_IN_PROGRESS", "Another recovery run has not finished"))
                .when(runs)
                .startRecovery(any(), any(), any(), any(), anyLong(), anyLong());

        assertThatThrownBy(() -> service.recoveryRun(SCOPE, "operator", INCIDENT, 0))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_RUN_IN_PROGRESS"));

        verify(control, never()).ticket(any(), any());
        verify(control, never()).submit(any(), any());
    }

    @Test
    void evidenceThatTheControlPlaneRefusedIsStatedAndNeverHidden() {
        when(control.submit(eq(INCIDENT), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "UNREACHABLE"));

        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        assertThat(result.evidenceKept()).isFalse();
        assertThat(result.evidenceReceipt()).isEqualTo("UNREACHABLE");
    }

    @Test
    void aSourceThatCannotAnswerNeverLetsARunPass() {
        when(sources.walletEvidence(SCOPE, WALLET)).thenThrow(new IllegalStateException("unreachable"));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.FAILED), any(), eq(0), eq(TICKET), any());
    }

    @Test
    void blockedWorkIsUncertainAndNotInFlight() {
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(), Set.of(UUID.randomUUID())));

        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        ArgumentCaptor<RunTotals> totals = ArgumentCaptor.forClass(RunTotals.class);
        verify(runs).finishRecovery(any(), eq(RunStatus.INCONCLUSIVE), totals.capture(), eq(0), eq(TICKET), any());
        assertThat(totals.getValue()).isEqualTo(new RunTotals(0, 0, 0, 0, 0, 1));
        assertThat(result.uncertain()).isEqualTo(1);
    }

    @Test
    void workThatStillAdvancesIsInFlightAndNeverPasses() {
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(UUID.randomUUID()), Set.of()));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        ArgumentCaptor<RunTotals> totals = ArgumentCaptor.forClass(RunTotals.class);
        verify(runs).finishRecovery(any(), eq(RunStatus.INCONCLUSIVE), totals.capture(), eq(0), eq(TICKET), any());
        assertThat(totals.getValue()).isEqualTo(new RunTotals(0, 1, 0, 0, 0, 0));
    }

    @Test
    void aFreezeThatTheWalletLostIsFoundFrozenAgainAndRememberedAtItsNewSequence() {
        when(runs.recordedFreezeSequence(SCOPE, WALLET)).thenReturn(2L);
        when(sources.walletEvidence(SCOPE, WALLET))
                .thenReturn(
                        new WalletEvidence(1, "ACTIVE", 0, List.of()),
                        new WalletEvidence(1, "ACTIVE", 0, List.of()),
                        new WalletEvidence(1, "FROZEN", 1, List.of()));

        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(freezer).freeze(eq(SCOPE), eq(WALLET), any());
        verify(runs).recordFreeze(eq(SCOPE), eq(WALLET), any(), eq(1L), eq(true));
        verify(runs).finishRecovery(any(), eq(RunStatus.DISCREPANCIES), any(), eq(1), eq(TICKET), any());
        assertThat(result.findings()).isEqualTo(1);
    }

    @Test
    void aWalletThatOnlyTransactionsRecordsIsAFindingAndNeverPassedOver() {
        UUID forgotten = UUID.randomUUID();
        when(wallets.walletIds(SCOPE)).thenReturn(List.of());
        when(sources.recordedWallets(SCOPE)).thenReturn(List.of(forgotten));
        when(operations.open(SCOPE, forgotten)).thenReturn(new OpenOperations(Set.of(), Set.of()));

        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        ArgumentCaptor<RunTotals> totals = ArgumentCaptor.forClass(RunTotals.class);
        verify(runs).finishRecovery(any(), eq(RunStatus.DISCREPANCIES), totals.capture(), eq(1), eq(TICKET), any());
        assertThat(totals.getValue()).isEqualTo(new RunTotals(0, 0, 0, 1, 0, 0));
        assertThat(result.findings()).isEqualTo(1);
        verify(runs).recordFinding(any(), eq(SCOPE), eq(forgotten), any());
        // Nothing can be frozen or read for a wallet that the Wallet does not know.
        verify(freezer, never()).freeze(any(), any(), any());
        verify(wallets, never()).read(SCOPE, forgotten);
    }

    /**
     * One discrepant wallet and one that is not yet examined: the findings are stated, but the run is inconclusive,
     * because the control plane resolves findings one by one and must never see this run as resolved.
     */
    @Test
    void aDiscrepantWalletBesideAnUnexaminedOneMakesTheRunInconclusiveNotDiscrepancies() {
        UUID forgotten = UUID.randomUUID();
        when(sources.recordedWallets(SCOPE)).thenReturn(List.of(forgotten));
        when(operations.open(SCOPE, forgotten)).thenReturn(new OpenOperations(Set.of(), Set.of()));
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(UUID.randomUUID()), Set.of()));

        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        ArgumentCaptor<RunTotals> totals = ArgumentCaptor.forClass(RunTotals.class);
        verify(runs).finishRecovery(any(), eq(RunStatus.INCONCLUSIVE), totals.capture(), eq(1), eq(TICKET), any());
        assertThat(totals.getValue()).isEqualTo(new RunTotals(0, 1, 0, 1, 0, 0));
        assertThat(result.findings()).isEqualTo(1);
        assertThat(result.run()).isNotNull();
        ArgumentCaptor<byte[]> statement = ArgumentCaptor.forClass(byte[].class);
        verify(control).submit(eq(INCIDENT), statement.capture());
        assertThat(new String(statement.getValue(), StandardCharsets.UTF_8))
                .contains("status=INCONCLUSIVE\n")
                .contains("finding=");
    }

    @Test
    void zeroListedWalletsWithoutAnyRecordIsNotAFinding() {
        when(wallets.walletIds(SCOPE)).thenReturn(List.of());
        when(sources.recordedWallets(SCOPE)).thenReturn(List.of());

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.PASSED), any(), eq(0), eq(TICKET), any());
    }

    @Test
    void theWalletsThatTransactionsRecordsAreListedBeforeTheWalletsThatTheWalletLists() {
        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        var order = org.mockito.Mockito.inOrder(sources, wallets);
        order.verify(sources).recordedWallets(SCOPE);
        order.verify(wallets).walletIds(SCOPE);
    }

    @Test
    void aSourceThatCannotListTheRecordedWalletsFailsTheRun() {
        when(sources.recordedWallets(SCOPE)).thenThrow(new IllegalStateException("unreachable"));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.FAILED), any(), eq(0), eq(TICKET), any());
    }

    @Test
    void aWalletThatIsListedByBothIsNotReportedAsUnknown() {
        when(sources.recordedWallets(SCOPE)).thenReturn(List.of(WALLET));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.PASSED), any(), eq(0), eq(TICKET), any());
    }

    @Test
    void aRunWhoseEpochChangedIsNoEvidenceOfThatEpoch() {
        when(epochs.currentEpoch()).thenReturn(EPOCH, EPOCH + 1);

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.FAILED), any(), eq(0), eq(TICKET), any());
    }

    @Test
    void aRunAdmittedInAnotherEpochThanItsOwnIsNotStarted() {
        when(epochs.currentEpoch()).thenReturn(EPOCH - 1);

        assertThatThrownBy(() -> service.recoveryRun(SCOPE, "operator", INCIDENT, 0))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH"));

        verify(runs, never()).startRecovery(any(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test
    void aRunOfAnotherIncidentThanTheAdmittedOneIsNotStarted() {
        assertThatThrownBy(() -> service.recoveryRun(SCOPE, "operator", UUID.randomUUID(), 0))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INCIDENT_MISMATCH"));

        verify(runs, never()).startRecovery(any(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test
    void aRunWhoseEpochPassedAfterItEndedStatesNothing() {
        when(epochs.currentEpoch()).thenReturn(EPOCH, EPOCH, EPOCH + 1);

        var result = service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.PASSED), any(), eq(0), eq(TICKET), any());
        verify(control, never()).submit(any(), any());
        assertThat(result.evidenceReceipt()).isEqualTo("EPOCH_CHANGED");
        assertThat(result.evidenceDigest()).isNull();
    }

    @Test
    void aRunWithoutALeaseIsNotStarted() {
        when(epochs.currentEpoch())
                .thenThrow(new Problem(ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "No lease", true));

        assertThatThrownBy(() -> service.recoveryRun(SCOPE, "operator", INCIDENT, 0))
                .isInstanceOf(Problem.class);

        verify(runs, never()).startRecovery(any(), any(), any(), any(), anyLong(), anyLong());
    }

    @Test
    void aServiceWithoutRecoverySourcesRefuses() {
        ReconciliationService plain = new ReconciliationService(
                wallets,
                ledger,
                operations,
                freezer,
                runs,
                mock(ReconciliationEvents.class),
                mock(ReconciliationMetrics.class),
                INLINE,
                1,
                2,
                Duration.ZERO);

        assertThatThrownBy(() -> plain.recoveryRun(SCOPE, "operator", INCIDENT, 0))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anInfrastructureFailureOfTheFreezeFailsTheRun() {
        when(runs.recordedFreezeSequence(SCOPE, WALLET)).thenReturn(2L);
        doThrow(new IllegalStateException("unreachable")).when(freezer).freeze(any(), any(), any());

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.FAILED), any(), eq(1), eq(TICKET), any());
    }

    /** A routine run froze the wallet already: a Wallet that cannot give its freeze evidence must not fail it. */
    @Test
    void aRoutineRunSurvivesAWalletThatCannotGiveItsFreezeEvidenceAfterTheFreeze() {
        when(wallets.read(SCOPE, WALLET))
                .thenReturn(new WalletReading.Stable(new WalletSnapshot(
                        CurrencyUnit.XTS,
                        Money.parse("5.00", CurrencyUnit.XTS),
                        Money.zero(CurrencyUnit.XTS),
                        1,
                        List.of())));
        when(sources.walletEvidence(SCOPE, WALLET)).thenThrow(new IllegalStateException("unreachable"));

        service.run(SCOPE, "operator");

        verify(freezer).freeze(eq(SCOPE), eq(WALLET), any());
        verify(runs).finish(any(), eq(RunStatus.DISCREPANCIES), any());
        verify(runs, never()).recordFreeze(any(), any(), any(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    // ---- ADR-024 slice H1-C: the pending operations that the run read ----

    private String statedStatement() {
        ArgumentCaptor<byte[]> statement = ArgumentCaptor.forClass(byte[].class);
        verify(control).submit(eq(INCIDENT), statement.capture());
        return new String(statement.getValue(), StandardCharsets.UTF_8);
    }

    @Test
    void theRunStatesTheSortedPendingOperationsItReadForTheScopeThoseThatAdvanceAndThoseThatWait() {
        UUID advancing = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
        UUID waiting = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(Set.of(advancing), Set.of(waiting)));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        assertThat(statedStatement())
                .contains("pending-operations=2\npending-operations-digest="
                        + com.ebenyra.common.domain.identity.Digests.sha256Hex(waiting + "\n" + advancing) + "\n");
    }

    @Test
    void thePendingOperationsOfAWalletThatTheWalletForgotAreReadToo() {
        UUID forgotten = UUID.randomUUID();
        UUID pending = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        when(wallets.walletIds(SCOPE)).thenReturn(List.of());
        when(sources.recordedWallets(SCOPE)).thenReturn(List.of(forgotten));
        when(operations.open(SCOPE, forgotten)).thenReturn(new OpenOperations(Set.of(pending), Set.of()));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        assertThat(statedStatement())
                .contains("pending-operations=1\npending-operations-digest="
                        + com.ebenyra.common.domain.identity.Digests.sha256Hex(pending.toString()) + "\n");
    }

    @Test
    void aRunThatReadMorePendingOperationsThanAStatementCarriesFailsAndStatesNone() {
        Set<UUID> many = new java.util.HashSet<>();
        for (int n = 0; n <= com.ebenyra.reconciliation.domain.RecoveryRunEvidence.MAX_PENDING_OPERATIONS; n++) {
            many.add(new UUID(0, n));
        }
        when(operations.open(SCOPE, WALLET)).thenReturn(new OpenOperations(many, Set.of()));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        verify(runs).finishRecovery(any(), eq(RunStatus.FAILED), any(), eq(0), eq(TICKET), any());
        assertThat(statedStatement()).contains("status=FAILED\n").contains("pending-operations=0\n");
    }

    @Test
    void aWalletThatDisagreedIsJudgedByTwoReadingsAndTheRunStatesThePendingOperationsOfBoth() {
        UUID first = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        UUID second = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
        when(runs.recordedFreezeSequence(SCOPE, WALLET)).thenReturn(2L);
        when(sources.walletEvidence(SCOPE, WALLET))
                .thenReturn(
                        new WalletEvidence(1, "ACTIVE", 0, List.of()),
                        new WalletEvidence(1, "ACTIVE", 0, List.of()),
                        new WalletEvidence(1, "FROZEN", 1, List.of()));
        // Transactions lists one operation at the first reading and another at the reproduction of the drift.
        when(operations.open(SCOPE, WALLET))
                .thenReturn(new OpenOperations(Set.of(first), Set.of()), new OpenOperations(Set.of(second), Set.of()));

        service.recoveryRun(SCOPE, "operator", INCIDENT, 0);

        assertThat(statedStatement())
                .contains("pending-operations=2\npending-operations-digest="
                        + com.ebenyra.common.domain.identity.Digests.sha256Hex(first + "\n" + second) + "\n");
    }
}
