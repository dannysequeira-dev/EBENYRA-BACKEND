package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.LiftSandbox.HookedGate;
import com.ebenyra.infrastructure.dataaccess.SpringUnitOfWork;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.RecoveryEpochHeaderFilter;
import com.ebenyra.ledger.domain.service.dto.command.IntentDeclaration;
import com.ebenyra.ledger.domain.service.dto.command.PostingAccount;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.command.PostingSide;
import com.ebenyra.ledger.domain.service.ports.input.service.JournalCommandService;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedStep;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import com.ebenyra.transactions.domain.service.dto.command.QuarantineFinding;
import com.ebenyra.transactions.domain.service.ports.dataaccess.IncidentLock;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import com.ebenyra.transactions.domain.service.ports.output.OwnerReceipts;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.service.ports.output.SagaSteps;
import com.ebenyra.transactions.domain.service.saga.UnfinishedOperationResolver;
import com.ebenyra.transactions.domain.service.services.QuarantineServiceImpl;
import com.ebenyra.transactions.domain.service.services.ReassertionServiceImpl;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletCommandService;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * An earlier recovery must not borrow the admission or outbound lease of a later recovery. Real owner services,
 * repositories, PostgreSQL and signed test-control-plane leases; hooks place the transition outside the transaction,
 * before the actual admission. The fault proxies distinguish a refused send from one that reached the network.
 */
class RecoveryEpochBindingIT {

    private Kernel kernel;
    private RestoreScenario scenario;
    private TestControlPlane control;

    @BeforeEach
    void startServices() throws IOException {
        control = TestControlPlane.shared();
        control.reachable(true);
        control.answerEvidenceWith(200);
        control.reopen();
        kernel = new Kernel();
        scenario = new RestoreScenario(kernel);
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
                kernel.close();
            }
        }
    }

    /** Wait for both the real gate rows and the verified leases; no timing guesses in the race hooks. */
    private void awaitPhase(String phase) {
        scenario.awaitGates(phase.equals("RECONCILING") ? "FENCED" : phase);
        long epoch = control.epoch();
        UUID incident = control.incidentId();
        for (ConfigurableApplicationContext owner : List.of(kernel.wallet, kernel.ledger, kernel.transactions)) {
            FenceMonitor monitor = owner.getBean(FenceMonitor.class);
            Kernel.await(
                    () -> monitor.lease()
                            .filter(lease -> lease.epoch() == epoch
                                    && lease.statement().phase().equals(phase)
                                    && incident.toString()
                                            .equals(lease.statement().incident()))
                            .isPresent(),
                    held -> held);
        }
    }

    private void newIncidentIn(String phase) {
        scenario.incident();
        control.advance("FENCED");
        control.advance("RESTORING");
        scenario.awaitGates("REASSERTING");
        control.advance("REASSERTING");
        awaitPhase("REASSERTING");
        if (phase.equals("RECONCILING")) {
            control.advance("RECONCILING");
            awaitPhase("RECONCILING");
        }
    }

    private <T> T bean(Class<T> type) {
        return kernel.transactions.getBean(type);
    }

    private Scope scope() {
        return new Scope(kernel.tenant, kernel.book);
    }

    private SpringUnitOfWork unitOfWork(HookedGate gate) {
        return new SpringUnitOfWork(bean(PlatformTransactionManager.class), gate);
    }

    private long count(String sql, Object... parameters) {
        return kernel.count("transactions", sql, parameters);
    }

    private static String state(UUID operation) {
        return Databases.value(
                "transactions", "SELECT status || '/' || step FROM money_operation WHERE id = ?", operation);
    }

    private long committed(UUID operation) {
        return count(
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'MoneyOperationCommitted'",
                operation);
    }

    private void assertLaterAdmission(HookedGate gate, UUID incident, long epoch, Throwable failure) {
        assertThat(control.epoch()).isGreaterThan(epoch);
        assertThat(control.incidentId()).isNotEqualTo(incident);
        assertThat(gate.admitted.get())
                .as("the real gate admitted the later context")
                .isNotNull();
        assertThat(gate.admitted.get().epoch()).isEqualTo(control.epoch());
        assertThat(gate.admitted.get().incident())
                .isEqualTo(control.incidentId().toString());
        assertThat(gate.refusal.get()).isNull();
        assertThat(failure)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INCIDENT_MISMATCH"));
    }

    @Test
    void quarantineKeptByControlCannotBeAppliedUnderTheNextIncident() {
        newIncidentIn("RECONCILING");
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        UUID operation = UUID.randomUUID();
        String finding = "epoch-" + UUID.randomUUID();
        var entry = new QuarantineFinding(
                finding, QuarantineFinding.Category.OPERATION, operation, operation, "a".repeat(64));
        HookedGate gate = new HookedGate(bean(AdmissionGate.class));
        AtomicInteger submissions = new AtomicInteger();
        RecoveryControlEvidence realEvidence = bean(RecoveryControlEvidence.class);
        RecoveryControlEvidence racedEvidence = (id, statement) -> {
            var receipt = realEvidence.submit(id, statement);
            if (submissions.incrementAndGet() == 1) {
                assertThat(receipt.kept()).isTrue();
                newIncidentIn("RECONCILING");
            }
            return receipt;
        };
        var service = new QuarantineServiceImpl(bean(Quarantines.class), racedEvidence, gate, unitOfWork(gate));

        Throwable failure = catchThrowable(() -> service.quarantine(incident, scope(), List.of(entry)));

        assertThat(count("SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", finding))
                .isZero();
        assertThat(submissions.get()).isOne();
        assertLaterAdmission(gate, incident, epoch, failure);
    }

    @Test
    void staleReassertionDoesNotSendEffectsOrKeepAPassUnderTheNextIncident() {
        UUID wallet = kernel.fundedWallet("100.00");
        Balance balance = kernel.balance(wallet);
        assertThat(bean(RestoreRecords.class).recordedSteps(scope()))
                .extracting(RecordedStep::step)
                .contains(Step.LEDGER_POST, Step.WALLET_CREDIT);
        newIncidentIn("REASSERTING");
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        HookedGate gate = new HookedGate(bean(AdmissionGate.class));
        gate.armAfterEpochRead(() -> newIncidentIn("REASSERTING"));
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/credits");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        AtomicInteger submissions = new AtomicInteger();
        RecoveryControlEvidence realEvidence = bean(RecoveryControlEvidence.class);
        RecoveryControlEvidence observedEvidence = (id, statement) -> {
            submissions.incrementAndGet();
            return realEvidence.submit(id, statement);
        };
        var service = new ReassertionServiceImpl(
                bean(RestoreRecords.class),
                bean(MoneyOperations.class),
                bean(SagaSteps.class),
                observedEvidence,
                gate,
                unitOfWork(gate),
                bean(IncidentLock.class),
                bean(UnfinishedOperationResolver.class));

        Throwable failure = catchThrowable(() -> service.reassert(incident, scope()));

        assertThat(kernel.walletLink.injectedCount()).as("no stale Wallet POST").isZero();
        assertThat(kernel.ledgerLink.injectedCount()).as("no stale Ledger POST").isZero();
        assertThat(count("SELECT count(*) FROM restore_step WHERE incident_id = ?", incident))
                .isZero();
        assertThat(count("SELECT count(*) FROM restore_pass WHERE incident_id = ?", incident))
                .isZero();
        assertThat(count("SELECT count(*) FROM recovery_escalation WHERE incident_id = ?", incident))
                .isZero();
        assertThat(submissions.get()).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(balance);
        assertLaterAdmission(gate, incident, epoch, failure);
    }

    @Test
    void aConfirmedReceiptCannotFinishAnOperationUnderTheNextIncident() {
        // Keep the background retry worker from racing the direct resolution under test.
        kernel.transactions.close();
        kernel.startTransactions("--ebenyra.recovery.enabled=false");
        awaitPhase("OPEN");
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit =
                Kernel.pending(kernel.deposit(wallet, "25.00", Kernel.key())).id("operationId");
        assertThat(state(deposit)).isEqualTo("PENDING/WALLET_CREDIT");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        long receipts = count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit);
        long movements = kernel.movementsFor(deposit);
        long journals = kernel.journalsFor(deposit);
        newIncidentIn("REASSERTING");
        kernel.walletLink.heal();
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        HookedGate gate = new HookedGate(bean(AdmissionGate.class));
        AtomicBoolean shifted = new AtomicBoolean();
        OwnerReceipts realReceipts = bean(OwnerReceipts.class);
        OwnerReceipts racedReceipts = (operation, step) -> {
            OwnerAnswer answer = realReceipts.read(operation, step);
            if (operation.id().equals(deposit) && step == Step.WALLET_CREDIT && shifted.compareAndSet(false, true)) {
                assertThat(answer).isInstanceOf(OwnerAnswer.Confirmed.class);
                newIncidentIn("REASSERTING");
            }
            return answer;
        };
        var resolver = new UnfinishedOperationResolver(
                bean(MoneyOperations.class),
                bean(Reservations.class),
                bean(OperationEvents.class),
                racedReceipts,
                bean(RestoreRecords.class),
                bean(MoneyMetrics.class),
                unitOfWork(gate));

        Throwable failure = catchThrowable(() -> resolver.resolve(incident, epoch, 1, scope()));

        assertThat(shifted.get()).isTrue();
        assertThat(state(deposit)).isEqualTo("PENDING/WALLET_CREDIT");
        assertThat(count(
                        "SELECT count(*) FROM restore_operation WHERE incident_id = ? AND operation_id = ?",
                        incident,
                        deposit))
                .isZero();
        assertThat(count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit))
                .isEqualTo(receipts);
        assertThat(committed(deposit)).isZero();
        assertLaterAdmission(gate, incident, epoch, failure);

        // The same real receipt is usable by a new run in its own context, exactly once.
        var resolved = resolver.resolve(control.incidentId(), control.epoch(), 1, scope());
        assertThat(resolved.complete()).isTrue();
        assertThat(resolved.changed()).isOne();
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(count(
                        "SELECT count(*) FROM restore_operation WHERE incident_id = ? AND operation_id = ?",
                        control.incidentId(),
                        deposit))
                .isOne();
        assertThat(committed(deposit)).isOne();
        assertThat(kernel.movementsFor(deposit)).isEqualTo(movements);
        assertThat(kernel.journalsFor(deposit)).isEqualTo(journals);
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
    }

    @Test
    void bothOwnersReceiveOnlyReassertionsOfTheMatchingIncidentAndEpoch() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID deposit =
                Kernel.succeeded(kernel.deposit(wallet, "25.00", Kernel.key())).id("operationId");
        MoneyOperation operation = bean(MoneyOperations.class).require(deposit);
        long movements = kernel.movementsFor(deposit);
        long journals = kernel.journalsFor(deposit);
        newIncidentIn("REASSERTING");
        UUID incident = control.incidentId();
        long epoch = control.epoch();
        SagaSteps steps = bean(SagaSteps.class);
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/credits");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");

        for (Step step : List.of(Step.WALLET_CREDIT, Step.LEDGER_POST)) {
            MoneyOperation command = operation.atStep(step);
            assertThat(steps.reassert(command, command.command(), incident, epoch - 1))
                    .isEqualTo(new StepResult.Unknown("NO_RESPONSE"));
            assertThat(steps.reassert(command, command.command(), UUID.randomUUID(), epoch))
                    .isEqualTo(new StepResult.Unknown("NO_RESPONSE"));
            // The scoped recovery context must not leak into an ordinary send.
            assertThat(steps.execute(command, command.command())).isEqualTo(new StepResult.Unknown("NO_RESPONSE"));
        }
        assertThat(kernel.walletLink.injectedCount()).isZero();
        assertThat(kernel.ledgerLink.injectedCount()).isZero();

        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        for (Step step : List.of(Step.WALLET_CREDIT, Step.LEDGER_POST)) {
            MoneyOperation command = operation.atStep(step);
            assertThat(steps.reassert(command, command.command(), incident, epoch))
                    .isInstanceOf(StepResult.Applied.class);
        }
        assertThat(kernel.movementsFor(deposit)).isEqualTo(movements).isOne();
        assertThat(kernel.journalsFor(deposit)).isEqualTo(journals).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
    }

    /**
     * The real header filter and owner use case, with a controlled servlet chain. The epoch moves after the
     * filter accepted it but before the real UnitOfWork admits the effect against PostgreSQL.
     */
    private void refuseDelayedOwnerRequest(
            ConfigurableApplicationContext owner, String pattern, String path, Runnable effect) {
        newIncidentIn("REASSERTING");
        long oldEpoch = control.epoch();
        var filter = new RecoveryEpochHeaderFilter(owner.getBean(FenceMonitor.class), List.of(pattern));
        var request = new MockHttpServletRequest("POST", path);
        request.addHeader(RecoveryEpochHeaderFilter.HEADER, Long.toString(oldEpoch));
        var response = new MockHttpServletResponse();
        AtomicBoolean entered = new AtomicBoolean();

        Throwable failure = catchThrowable(() -> filter.doFilter(request, response, (req, res) -> {
            entered.set(true);
            newIncidentIn("REASSERTING");
            effect.run();
        }));

        assertThat(entered.get())
                .as("the header check did accept the original request")
                .isTrue();
        assertThat(control.epoch()).isGreaterThan(oldEpoch);
        assertThat(failure).isInstanceOfSatisfying(Problem.class, problem -> {
            assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH");
            assertThat(problem.retryable()).isTrue();
        });

        // After the exception the request's scoped epoch must not leak to unrelated work on this thread.
        long admitted =
                owner.getBean(UnitOfWork.class).admittedWith(AdmissionMode.REASSERT, context -> context.epoch());
        assertThat(admitted).isEqualTo(control.epoch());
    }

    @Test
    void aDelayedWalletRequestCannotBorrowTheNewEpochAfterPassingTheHeaderFilter() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        UUID hold = UUID.randomUUID();
        String key = Kernel.key();
        WalletCommandService commands = kernel.wallet.getBean(WalletCommandService.class);

        refuseDelayedOwnerRequest(
                kernel.wallet,
                "/internal/v1/wallets/*/holds",
                "/internal/v1/wallets/" + wallet + "/holds",
                () -> commands.hold(
                        scope(),
                        wallet,
                        key,
                        operation,
                        hold,
                        Money.ofMinor(CurrencyUnit.XTS, 2500),
                        "a".repeat(64),
                        true));

        assertThat(kernel.movementsFor(operation)).isZero();
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet))
                .isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
    }

    @Test
    void aDelayedLedgerRequestCannotBorrowTheNewEpochAfterPassingTheHeaderFilter() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        String key = Kernel.key();
        JournalCommandService commands = kernel.ledger.getBean(JournalCommandService.class);
        String position = kernel.ledgerPosition(wallet);

        refuseDelayedOwnerRequest(
                kernel.ledger,
                "/internal/v1/journals",
                "/internal/v1/journals",
                () -> commands.post(
                        scope(),
                        key,
                        operation,
                        CurrencyUnit.XTS,
                        List.of(
                                new PostingLine(
                                        PostingAccount.SYNTHETIC_FUNDING_CLEARING, null, PostingSide.D, "25.00"),
                                new PostingLine(
                                        PostingAccount.PLAYER_CASH_LIABILITY,
                                        wallet.toString(),
                                        PostingSide.C,
                                        "25.00")),
                        new IntentDeclaration("a".repeat(64), null),
                        true));

        assertThat(kernel.journalsFor(operation)).isZero();
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo(position);
    }
}
