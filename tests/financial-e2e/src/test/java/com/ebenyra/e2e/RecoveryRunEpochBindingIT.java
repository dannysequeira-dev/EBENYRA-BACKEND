package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.infrastructure.dataaccess.SpringUnitOfWork;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.reconciliation.application.ReconciliationService;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.application.port.RecoveryControlEvidence;
import com.ebenyra.reconciliation.application.port.RecoverySources;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import com.ebenyra.reconciliation.domain.RunStatus;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * A recovery run of one incident must not write, pass or state evidence under a later one. Real owner services, the
 * reconciliation service, PostgreSQL and signed test-control-plane leases; each test moves to the next incident at
 * one exact call of one port, so that no timing decides the outcome.
 */
class RecoveryRunEpochBindingIT {

    private Kernel kernel;
    private RestoreScenario scenario;
    private TestControlPlane control;
    private ConfigurableApplicationContext reconciliation;

    @BeforeEach
    void startServices() throws IOException {
        control = TestControlPlane.shared();
        control.reachable(true);
        control.answerEvidenceWith(200);
        control.answerTicketsWith(200);
        control.reopen();
        kernel = new Kernel();
        scenario = new RestoreScenario(kernel);
        reconciliation = kernel.startReconciliation();
        awaitPhase("OPEN");
    }

    @AfterEach
    void stopServices() {
        if (kernel != null) {
            try {
                kernel.walletLink.heal();
                kernel.ledgerLink.heal();
                control.reopen();
                awaitPhase("OPEN");
            } finally {
                if (reconciliation != null) {
                    reconciliation.close();
                }
                kernel.close();
            }
        }
    }

    /** Wait for the gate rows and the verified leases of all four services. */
    private void awaitPhase(String phase) {
        String gate = phase.equals("RECONCILING") ? "FENCED" : phase;
        scenario.awaitGates(gate);
        long epoch = control.epoch();
        String incident = control.incidentId().toString();
        Kernel.await(
                () -> Databases.value("reconciliation", "SELECT concat(epoch, '|', phase) FROM recovery_gate"),
                row -> row.equals(epoch + "|" + gate));
        for (ConfigurableApplicationContext service :
                new ConfigurableApplicationContext[] {kernel.wallet, kernel.ledger, kernel.transactions, reconciliation
                }) {
            FenceMonitor monitor = service.getBean(FenceMonitor.class);
            Kernel.await(
                    () -> monitor.lease()
                            .filter(lease -> lease.epoch() == epoch
                                    && lease.statement().phase().equals(phase)
                                    && incident.equals(lease.statement().incident()))
                            .isPresent(),
                    held -> held);
        }
    }

    private void nextIncident() {
        scenario.incident();
        control.advance("FENCED");
        control.advance("RESTORING");
        scenario.awaitGates("REASSERTING");
        control.advance("REASSERTING");
        awaitPhase("REASSERTING");
        control.advance("RECONCILING");
        awaitPhase("RECONCILING");
    }

    /** Runs the action once, before or after the nth call of one method of a port. */
    @SuppressWarnings("unchecked")
    private static <T> T at(Class<T> port, T real, String method, int nth, boolean before, Runnable action) {
        AtomicInteger calls = new AtomicInteger();
        return (T) Proxy.newProxyInstance(port.getClassLoader(), new Class<?>[] {port}, (proxy, called, arguments) -> {
            boolean hit = called.getName().equals(method) && calls.incrementAndGet() == nth;
            if (hit && before) {
                action.run();
            }
            try {
                Object result = called.invoke(real, arguments);
                if (hit && !before) {
                    action.run();
                }
                return result;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    private <T> T bean(Class<T> type) {
        return reconciliation.getBean(type);
    }

    private ReconciliationService service(AdmissionGate gate, WalletFreeze freezer) {
        return new ReconciliationService(
                bean(WalletSource.class),
                bean(LedgerSource.class),
                bean(InFlightOperations.class),
                freezer,
                bean(ReconciliationRuns.class),
                bean(ReconciliationEvents.class),
                bean(ReconciliationMetrics.class),
                new SpringUnitOfWork(bean(PlatformTransactionManager.class), gate),
                1,
                3,
                Duration.ofMillis(50),
                bean(RecoverySources.class),
                bean(RecoveryControlEvidence.class),
                gate);
    }

    /** The service with the next incident declared just before its nth admitted transaction. */
    private ReconciliationService movingAtAdmission(int nth) {
        AdmissionGate gate = at(AdmissionGate.class, bean(AdmissionGate.class), "admit", nth, true, this::nextIncident);
        return service(gate, bean(WalletFreeze.class));
    }

    private Scope scope() {
        return new Scope(kernel.tenant, kernel.book);
    }

    private long count(String sql, Object... parameters) {
        return kernel.count("reconciliation", sql, parameters);
    }

    private long endedFailedInEpoch(UUID incident, long epoch) {
        return count(
                "SELECT count(*) FROM reconciliation_run WHERE incident_id = ? AND recovery_epoch = ?"
                        + " AND status = 'FAILED' AND evidence_digest IS NULL",
                incident,
                epoch);
    }

    private boolean frozen(UUID wallet) {
        return kernel.count("wallet", "SELECT count(*) FROM wallet_account WHERE id = ? AND status = 'FROZEN'", wallet)
                == 1;
    }

    /** A wallet whose database lost a reservation that the other owners still hold. */
    private UUID walletThatDisagrees() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        kernel.reserved(wallet, "40.00");
        Databases.restoreKeepingTheDump("wallet");
        scenario.awaitWallet();
        return wallet;
    }

    private void theNextIncidentIsNotBlocked(RunStatus expected) {
        var later = bean(ReconciliationService.class).recoveryRun(scope(), "operator", control.incidentId(), 0);
        assertThat(later.run().status()).isEqualTo(expected);
        assertThat(later.epoch()).isEqualTo(control.epoch());
        assertThat(later.evidenceKept()).isTrue();
    }

    @Test
    void aRunIsNotCreatedWhenTheIncidentPassedBeforeItsAdmission() {
        nextIncident();
        UUID incident = control.incidentId();

        Throwable failure = catchThrowable(() -> movingAtAdmission(1).recoveryRun(scope(), "operator", incident, 0));

        assertThat(failure)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INCIDENT_MISMATCH"));
        assertThat(count("SELECT count(*) FROM reconciliation_run WHERE incident_id = ?", incident))
                .isZero();
    }

    @Test
    void aCleanRunWhoseIncidentPassedBeforeItEndedNeverPassesAndStatesNothing() {
        kernel.fundedWallet("100.00");
        nextIncident();
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        control.clearEvidence();

        // The admissions of a run without findings: its start and its end.
        var result = movingAtAdmission(2).recoveryRun(scope(), "operator", incident, 0);

        assertThat(control.epoch()).isGreaterThan(epoch);
        assertThat(result.run().status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.evidenceReceipt()).isEqualTo("EPOCH_CHANGED");
        assertThat(result.evidenceKept()).isFalse();
        assertThat(result.evidenceDigest()).isNull();
        assertThat(control.evidenceStatements()).isEmpty();
        assertThat(endedFailedInEpoch(incident, epoch)).isOne();
        theNextIncidentIsNotBlocked(RunStatus.PASSED);
    }

    @Test
    void aFindingOfAPassedIncidentIsNotRecordedButTheWalletIsStillFrozen() {
        UUID wallet = walletThatDisagrees();
        nextIncident();
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        control.clearEvidence();

        // The second admission is the one of the first finding.
        var result = movingAtAdmission(2).recoveryRun(scope(), "operator", incident, 0);

        assertThat(result.run().status()).isEqualTo(RunStatus.FAILED);
        assertThat(count(
                        "SELECT count(*) FROM discrepancy WHERE run_id = ?",
                        result.run().runId()))
                .isZero();
        assertThat(frozen(wallet)).isTrue();
        assertThat(count("SELECT count(*) FROM wallet_freeze_record WHERE wallet_id = ? AND NOT baseline", wallet))
                .isOne();
        assertThat(control.evidenceStatements()).isEmpty();
        assertThat(endedFailedInEpoch(incident, epoch)).isOne();
        theNextIncidentIsNotBlocked(RunStatus.DISCREPANCIES);
    }

    /**
     * A run finds a freeze lost in a restore of the Wallet, and the next incident is declared between its freeze and
     * the record of it. A baseline written then would replace the higher sequence that was recorded before, and a
     * later loss would pass unnoticed.
     */
    @Test
    void anObsoleteRunCannotReplaceTheFreezeBaseline() {
        UUID wallet = walletThatDisagrees();
        nextIncident();
        ReconciliationService current = bean(ReconciliationService.class);
        current.recoveryRun(scope(), "operator", control.incidentId(), 0);
        current.recoveryRun(scope(), "operator", control.incidentId(), 0);
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        // The restored database brings back an old gate row: wait until the Wallet follows its lease again.
        awaitPhase("RECONCILING");
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        control.clearEvidence();
        WalletFreeze freezer = at(WalletFreeze.class, bean(WalletFreeze.class), "freeze", 1, false, this::nextIncident);

        var result = service(bean(AdmissionGate.class), freezer).recoveryRun(scope(), "operator", incident, 0);

        UUID runId = result.run().runId();
        assertThat(result.run().status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.evidenceReceipt()).isEqualTo("EPOCH_CHANGED");
        assertThat(control.evidenceStatements()).isEmpty();
        assertThat(endedFailedInEpoch(incident, epoch)).isOne();
        assertThat(frozen(wallet)).isTrue();
        // Recorded in its own epoch, before the next incident.
        assertThat(count("SELECT count(*) FROM discrepancy WHERE run_id = ? AND kind = 'FREEZE_REGRESSION'", runId))
                .isOne();
        assertThat(count("SELECT count(*) FROM discrepancy WHERE run_id = ? AND wallet_frozen", runId))
                .isZero();
        assertThat(count("SELECT count(*) FROM wallet_freeze_record WHERE run_id = ? AND baseline", runId))
                .isZero();
        assertThat(bean(ReconciliationRuns.class).recordedFreezeSequence(scope(), wallet))
                .isEqualTo(2);

        // The wallet is released at the sequence of the obsolete run, which is below the one recorded before the
        // restore: a run of the next incident still finds the loss, and only that run sets the new baseline.
        control.reopen();
        awaitPhase("OPEN");
        release(wallet);
        theNextIncidentIsNotBlocked(RunStatus.DISCREPANCIES);
        assertThat(frozen(wallet)).isTrue();
        assertThat(count(
                        "SELECT count(*) FROM wallet_freeze_record r JOIN reconciliation_run n ON n.id = r.run_id"
                                + " WHERE r.wallet_id = ? AND r.baseline AND n.recovery_epoch = ?",
                        wallet,
                        control.epoch()))
                .isOne();
    }

    /** The governed release of a frozen wallet: one person asks, another approves. */
    private void release(UUID wallet) {
        Response request = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.RELEASE_MAKER,
                "/internal/v1/wallets/" + wallet + "/unfreeze-requests",
                kernel.body("reason", "reviewed after the restore"));
        assertThat(request.status()).as(request.body().toString()).isEqualTo(200);
        Response approval = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.RELEASE_CHECKER,
                "/internal/v1/wallets/" + wallet + "/unfreeze-approvals",
                kernel.body("requestId", request.id("requestId")));
        assertThat(approval.status()).as(approval.body().toString()).isEqualTo(200);
        assertThat(frozen(wallet)).isFalse();
    }

    @Test
    void aRoutineRunIsNotBoundToAnIncident() {
        kernel.fundedWallet("100.00");

        var run = movingAtAdmission(2).run(scope(), "operator");

        assertThat(run.status()).isEqualTo(RunStatus.PASSED);
    }
}
