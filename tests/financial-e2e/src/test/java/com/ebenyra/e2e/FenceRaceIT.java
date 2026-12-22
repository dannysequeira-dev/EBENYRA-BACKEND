package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What happens to work that is in flight when an incident starts, and to the workers of Transactions
 * while the services are fenced. The stand-in control plane starts the incident; the services react
 * as they would to the real one.
 */
class FenceRaceIT {

    private static final List<String> SERVICES = List.of("wallet", "ledger", "transactions");

    private static Kernel kernel;
    private static TestControlPlane control;

    @BeforeAll
    static void start() throws IOException {
        control = TestControlPlane.shared();
        kernel = new Kernel();
        awaitGates(control.epoch(), "OPEN");
    }

    @AfterAll
    static void stop() {
        kernel.close();
    }

    @AfterEach
    void leaveTheEnvironmentOpen() {
        kernel.ledgerLink.heal();
        kernel.walletLink.heal();
        control.reopen();
        awaitGates(control.epoch(), "OPEN");
        UUID wallet = funded("1.00");
        assertThat(wallet).isNotNull();
    }

    private static String gate(String service) {
        return Databases.value(service, "SELECT concat(epoch, '|', phase) FROM recovery_gate");
    }

    private static void awaitGates(long epoch, String phase) {
        for (String service : SERVICES) {
            Kernel.await(() -> gate(service), gate -> gate.equals(epoch + "|" + phase));
        }
    }

    /** Every service has told the control plane that its gate of this epoch is fenced. */
    private static void awaitAcknowledged(long epoch) {
        for (String service : SERVICES) {
            Kernel.await(
                    () -> control.reported(service),
                    report -> report != null
                            && report.gateEpoch() == epoch
                            && report.gatePhase().equals("FENCED"));
        }
    }

    /**
     * Transactions holds, in its own process, a lease of this epoch that is valid and in a phase of the fence, and its
     * gate is fenced. The control plane has the report of a service when it asks, which is before the service has the
     * answer; the lease is what an admission reads, so it is the lease that is waited for.
     */
    private static void awaitLeaseHeld(long epoch) {
        FenceMonitor monitor = kernel.transactions.getBean(FenceMonitor.class);
        Kernel.await(() -> gate("transactions"), gate -> gate.equals(epoch + "|FENCED"));
        Kernel.await(
                () -> monitor.lease()
                        .filter(lease -> lease.epoch() == epoch)
                        .map(lease -> lease.statement().phase())
                        .orElse("none"),
                phase -> phase.equals("FENCING") || phase.equals("FENCED"));
    }

    private static UUID funded(String amount) {
        UUID wallet = Kernel.await(
                        () -> kernel.post(
                                Kernel.url(kernel.wallet),
                                Kernel.PLAYER_ACCOUNT,
                                "/internal/v1/wallets",
                                kernel.body("playerRef", UUID.randomUUID(), "currency", "XTS")),
                        response -> response.status() == 200)
                .id("walletId");
        Response deposit = Kernel.await(
                () -> kernel.deposit(wallet, amount, Kernel.key()),
                response -> response.status() == 200 || response.status() == 202);
        if (deposit.status() == 202) {
            kernel.awaitStatus(Kernel.CASHIER, deposit.id("operationId"), "SUCCEEDED");
        }
        return wallet;
    }

    private static long count(String service, String table) {
        return kernel.count(service, "SELECT count(*) FROM " + table);
    }

    private static MoneyOperations store() {
        return kernel.transactions.getBean(MoneyOperations.class);
    }

    private static UnitOfWork transaction() {
        return kernel.transactions.getBean(UnitOfWork.class);
    }

    // ---- Work in flight when the incident starts ----

    private record Accepted(UUID wallet, UUID operation) {}

    /** A refused client waits a moment before it asks again. */
    private static void pause() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void incidentWithInFlightOperationsAdmitsNothingNewAfterAcknowledgement() throws Exception {
        List<UUID> wallets = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            wallets.add(funded("1000.00"));
        }
        ConcurrentLinkedQueue<Accepted> accepted = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Integer> unexpected = new ConcurrentLinkedQueue<>();
        AtomicInteger refused = new AtomicInteger();
        AtomicBoolean stop = new AtomicBoolean();
        Random random = new Random();

        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> load = new ArrayList<>();
            for (int worker = 0; worker < 30; worker++) {
                load.add(threads.submit(() -> {
                    while (!stop.get()) {
                        UUID wallet = wallets.get(random.nextInt(wallets.size()));
                        Response response = kernel.deposit(wallet, "1.00", Kernel.key());
                        if (response.status() == 200 || response.status() == 202) {
                            accepted.add(new Accepted(wallet, response.id("operationId")));
                        } else if (response.status() == 503) {
                            refused.incrementAndGet();
                            pause();
                        } else {
                            unexpected.add(response.status());
                        }
                    }
                }));
            }
            TimeUnit.MILLISECONDS.sleep(800);
            control.incident();
            long fenced = control.epoch();
            awaitAcknowledged(fenced);

            // From the moment that every service acknowledged the fence, nothing new is admitted,
            // although the load goes on.
            long movements = count("wallet", "wallet_movement");
            long holds = count("wallet", "fund_hold");
            long journals = count("ledger", "journal");
            long operations = count("transactions", "money_operation");
            TimeUnit.SECONDS.sleep(2);
            assertThat(count("wallet", "wallet_movement"))
                    .as("wallet movements")
                    .isEqualTo(movements);
            assertThat(count("wallet", "fund_hold")).as("holds").isEqualTo(holds);
            assertThat(count("ledger", "journal")).as("journals").isEqualTo(journals);
            assertThat(count("transactions", "money_operation"))
                    .as("operations")
                    .isEqualTo(operations);
            assertThat(refused.get()).as("intents refused during the fence").isPositive();

            stop.set(true);
            for (Future<?> worker : load) {
                worker.get();
            }
        }
        assertThat(unexpected).as("no other answer than accepted or refused").isEmpty();
        assertThat(accepted).as("some work was in flight").isNotEmpty();

        // Reopening lets the workers finish what was accepted. In this run each accepted operation ends with
        // one journal and one movement; that is what was observed, not a proof of exactly-once effects.
        control.reopen();
        awaitGates(control.epoch(), "OPEN");
        for (Accepted operation : accepted) {
            kernel.awaitStatus(Kernel.CASHIER, operation.operation(), "SUCCEEDED");
            assertThat(kernel.journalsFor(operation.operation()))
                    .as("journals of %s", operation.operation())
                    .isOne();
            assertThat(kernel.movementsFor(operation.operation()))
                    .as("movements of %s", operation.operation())
                    .isOne();
        }
        wallets.forEach(kernel::assertReconciled);
        long perWallet = accepted.stream()
                .filter(a -> a.wallet().equals(wallets.getFirst()))
                .count();
        assertThat(kernel.balance(wallets.getFirst()).available()).isEqualTo(String.format("%d.00", 1000 + perWallet));
    }

    // ---- Workers ----

    @Test
    void workerPausesWhenFenced() throws Exception {
        UUID wallet = funded("100.00");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        UUID operation =
                Kernel.pending(kernel.deposit(wallet, "5.00", Kernel.key())).id("operationId");
        control.incident();
        awaitAcknowledged(control.epoch());
        kernel.ledgerLink.heal();
        String leaseBefore =
                Databases.value("transactions", "SELECT lease_epoch FROM money_operation WHERE id = ?", operation);

        // Longer than the lease of the saga: the worker would have claimed it by now if it could.
        TimeUnit.SECONDS.sleep(6);

        assertThat(Databases.value("transactions", "SELECT lease_epoch FROM money_operation WHERE id = ?", operation))
                .isEqualTo(leaseBefore);
        assertThat(Databases.value("transactions", "SELECT status FROM money_operation WHERE id = ?", operation))
                .isEqualTo("PENDING");
        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("100.00", "0.00"));

        control.reopen();
        awaitGates(control.epoch(), "OPEN");
        kernel.awaitStatus(Kernel.CASHIER, operation, "SUCCEEDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("105.00", "0.00"));
    }

    @Test
    void expiryWorkerCannotCreateOperationWhenFenced() throws Exception {
        UUID wallet = funded("100.00");
        kernel.transactions.close();
        kernel.startTransactions("--ebenyra.reservations.expiry.CASINO=2s");
        try {
            awaitGates(control.epoch(), "OPEN");
            UUID reservation = kernel.reserved(wallet, "5.00");
            control.incident();
            awaitAcknowledged(control.epoch());

            // Well past the time-to-live.
            TimeUnit.SECONDS.sleep(5);

            assertThat(Databases.value(
                            "transactions",
                            "SELECT count(*) FROM money_operation WHERE reservation_id = ? AND type = 'CANCEL'",
                            reservation))
                    .isEqualTo("0");
            assertThat(Databases.value(
                            "transactions", "SELECT state FROM reservation WHERE reservation_id = ?", reservation))
                    .isEqualTo("RESERVED");

            control.reopen();
            awaitGates(control.epoch(), "OPEN");
            Kernel.await(
                    () -> Databases.value(
                            "transactions", "SELECT state FROM reservation WHERE reservation_id = ?", reservation),
                    state -> state.equals("VOIDED"));
            assertThat(Databases.value(
                            "transactions",
                            "SELECT count(*) FROM money_operation WHERE reservation_id = ? AND type = 'CANCEL'",
                            reservation))
                    .isEqualTo("1");
        } finally {
            kernel.transactions.close();
            kernel.startTransactions();
        }
    }

    @Test
    void stepOutcomeRecordedWhileFenced() {
        assertStepOutcomeRecordedWhileFenced();
    }

    /**
     * The control plane answers every lease half a second after it has recorded the request, which is below the
     * request timeout of the services. A report is then visible long before the lease that the service asked for: what
     * made the test above fail when it only waited for the report.
     */
    @Test
    void stepOutcomeRecordedWhileFencedWhenTheControlPlaneAnswersSlowly() {
        control.delayLeaseAnswers(Duration.ofMillis(500));
        try {
            assertStepOutcomeRecordedWhileFenced();
        } finally {
            control.delayLeaseAnswers(Duration.ZERO);
        }
    }

    private void assertStepOutcomeRecordedWhileFenced() {
        UUID wallet = funded("100.00");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        UUID operation =
                Kernel.pending(kernel.deposit(wallet, "5.00", Kernel.key())).id("operationId");
        control.incident();
        awaitAcknowledged(control.epoch());
        awaitLeaseHeld(control.epoch());
        MoneyOperation current = store().require(operation);
        long attempts = current.attempts();

        // Recording what already happened is a fact, so it is admitted in every phase.
        transaction()
                .admittedRun(
                        AdmissionMode.RECORD,
                        () -> store().defer(current, "RECORDED_WHILE_FENCED", Duration.ofSeconds(1)));

        assertThat(Databases.value("transactions", "SELECT status_reason FROM money_operation WHERE id = ?", operation))
                .isEqualTo("RECORDED_WHILE_FENCED");
        assertThat(Databases.value("transactions", "SELECT attempts FROM money_operation WHERE id = ?", operation))
                .isEqualTo(Long.toString(attempts + 1));
        // New work is not.
        for (AdmissionMode mode : List.of(AdmissionMode.REGULAR, AdmissionMode.INTAKE)) {
            assertThatThrownBy(() -> transaction()
                            .admittedRun(mode, () -> store().defer(current, "NEW_WORK", Duration.ofSeconds(1))))
                    .as(mode.name())
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_IN_PROGRESS"));
        }
        assertThat(Databases.value("transactions", "SELECT status_reason FROM money_operation WHERE id = ?", operation))
                .isEqualTo("RECORDED_WHILE_FENCED");
    }

    // ---- Intake opens last ----

    @Test
    void intakeOpensAfterOwners() {
        UUID wallet = funded("100.00");
        control.incident();
        awaitAcknowledged(control.epoch());

        // The owners open first, and take work that they are sent. Intake of new intents is still closed.
        control.reopenWithIntakeClosed();
        awaitGates(control.epoch(), "OPEN");
        // A service that is moving its gate has no lease for a moment, so wait for the steady answer.
        Response refused = Kernel.await(
                () -> kernel.deposit(wallet, "1.00", Kernel.key()),
                response -> "RECOVERY_IN_PROGRESS".equals(response.text("code")));
        assertThat(refused.status()).isEqualTo(503);
        Map<String, Object> hold = kernel.body(
                "commandKey",
                "owners-first-" + UUID.randomUUID(),
                "operationId",
                UUID.randomUUID(),
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "holdId",
                UUID.randomUUID(),
                "amount",
                "1.00",
                "currency",
                "XTS");
        Response applied = kernel.post(
                Kernel.url(kernel.wallet), Kernel.TRANSACTIONS, "/internal/v1/wallets/" + wallet + "/holds", hold);
        assertThat(applied.status()).isEqualTo(200);
        assertThat(applied.text("status")).isEqualTo("APPLIED");

        control.openIntake();
        Kernel.await(() -> kernel.deposit(wallet, "1.00", Kernel.key()).status(), status -> status == 200);
    }
}
