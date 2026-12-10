package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.RECOVERY_CHECKER;
import static com.ebenyra.e2e.Kernel.RECOVERY_MAKER;
import static com.ebenyra.e2e.Kernel.REVERSER;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.FaultProxy.Hold;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * A process that is killed without warning, at exact points of a money saga. The killed service runs
 * in its own JVM and ends by SIGKILL. It is stopped at a point either by holding a message in the
 * network or by holding a database lock that its transaction needs, never by waiting for time.
 */
class AbruptTerminationIT {

    /** The child must still be waiting when it is killed, however long the preparation takes. */
    private static final String[] PATIENT_SAGA_OWNER = {
        "--ebenyra.recovery.enabled=false", "--ebenyra.downstream.read-timeout=300s", "--ebenyra.recovery.lease=700s"
    };

    private static final String PATIENT_DATABASE =
            "--spring.datasource.hikari.data-source-properties.options=-c lock_timeout=120000"
                    + " -c statement_timeout=150000 -c transaction_timeout=150000";

    private Kernel kernel;
    private final ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor();

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        clients.shutdownNow();
        kernel.close();
    }

    /** A request that can be sent again unchanged, with the balances it must end at. */
    private record Intent(UUID wallet, String token, Supplier<Response> send, String available, String held) {}

    private record Boundary(
            String name, String step, boolean ledger, Function<UUID, String> path, Function<Kernel, Intent> prepare) {}

    private static Function<UUID, String> fixed(String path) {
        return wallet -> path;
    }

    private static Intent deposit(Kernel kernel) {
        UUID wallet = kernel.fundedWallet("1000.00");
        String key = key();
        return new Intent(wallet, CASHIER, () -> kernel.deposit(wallet, "25.00", key), "1025.00", "0.00");
    }

    private static Intent reserve(Kernel kernel) {
        UUID wallet = kernel.fundedWallet("1000.00");
        String key = key();
        return new Intent(
                wallet, CASINO, () -> kernel.reserve(CASINO, wallet, "CASINO", "100.00", key), "900.00", "100.00");
    }

    private static Intent decision(Kernel kernel, String kind) {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        String key = key();
        return switch (kind) {
            case "win" ->
                new Intent(wallet, CASINO, () -> kernel.win(CASINO, reservation, "250.00", key), "1150.00", "0.00");
            case "loss" ->
                new Intent(wallet, CASINO, () -> kernel.loss(CASINO, reservation, "100.00", key), "900.00", "0.00");
            default -> new Intent(wallet, CASINO, () -> kernel.cancel(CASINO, reservation, key), "1000.00", "0.00");
        };
    }

    private static Intent payout(Kernel kernel) {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "100.00", key()))
                .id("reservationId");
        String key = key();
        return new Intent(wallet, CASHIER, () -> kernel.payout(reservation, key), "900.00", "0.00");
    }

    /** A reversal of a settled stake: a win above, below or at the stake, or a loss. */
    private static Intent reversal(Kernel kernel, String grossReturn) {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                .id("reservationId");
        UUID settlement = succeeded(
                        grossReturn == null
                                ? kernel.loss(REVERSER, reservation, "100.00", key())
                                : kernel.win(REVERSER, reservation, grossReturn, key()))
                .id("operationId");
        String key = key();
        return new Intent(wallet, REVERSER, () -> kernel.reverse(REVERSER, settlement, key), "1000.00", "0.00");
    }

    /** Every remote step of every saga, including both directions and the net-zero reversal. */
    private static List<Boundary> everyRemoteStep() {
        return List.of(
                new Boundary("deposit verify", "WALLET_VERIFY", false, UUID::toString, AbruptTerminationIT::deposit),
                new Boundary("deposit post", "LEDGER_POST", true, fixed("/journals"), AbruptTerminationIT::deposit),
                new Boundary("deposit credit", "WALLET_CREDIT", false, fixed("/credits"), AbruptTerminationIT::deposit),
                new Boundary("reserve hold", "WALLET_HOLD", false, fixed("/holds"), AbruptTerminationIT::reserve),
                new Boundary("win bind", "WALLET_BIND", false, fixed("/binding"), k -> decision(k, "win")),
                new Boundary("win post", "LEDGER_POST", true, fixed("/journals"), k -> decision(k, "win")),
                new Boundary("win capture", "WALLET_CAPTURE", false, fixed("/capture"), k -> decision(k, "win")),
                new Boundary("loss bind", "WALLET_BIND", false, fixed("/binding"), k -> decision(k, "loss")),
                new Boundary("loss post", "LEDGER_POST", true, fixed("/journals"), k -> decision(k, "loss")),
                new Boundary("loss capture", "WALLET_CAPTURE", false, fixed("/capture"), k -> decision(k, "loss")),
                new Boundary("cancel bind", "WALLET_BIND", false, fixed("/binding"), k -> decision(k, "cancel")),
                new Boundary("cancel release", "WALLET_RELEASE", false, fixed("/release"), k -> decision(k, "cancel")),
                new Boundary("payout bind", "WALLET_BIND", false, fixed("/binding"), AbruptTerminationIT::payout),
                new Boundary("payout post", "LEDGER_POST", true, fixed("/journals"), AbruptTerminationIT::payout),
                new Boundary("payout capture", "WALLET_CAPTURE", false, fixed("/capture"), AbruptTerminationIT::payout),
                new Boundary("debit hold", "WALLET_HOLD", false, fixed("/holds"), k -> reversal(k, "250.00")),
                new Boundary("debit reverse", "LEDGER_REVERSE", true, fixed("/reversal"), k -> reversal(k, "250.00")),
                new Boundary("debit capture", "WALLET_CAPTURE", false, fixed("/capture"), k -> reversal(k, "250.00")),
                new Boundary("refund reverse", "LEDGER_REVERSE", true, fixed("/reversal"), k -> reversal(k, null)),
                new Boundary("refund credit", "WALLET_CREDIT", false, fixed("/credits"), k -> reversal(k, null)),
                new Boundary("push reverse", "LEDGER_REVERSE", true, fixed("/reversal"), k -> reversal(k, "100.00")));
    }

    private record Interrupted(String name, String step, boolean ownerCommitted, Intent intent, UUID operation) {}

    private static String pendingOperation(UUID wallet) {
        return Databases.value(
                "transactions", "SELECT id FROM money_operation WHERE wallet_id = ? AND status = 'PENDING'", wallet);
    }

    /** What the owner of a step has committed under the command key of that step. */
    private static String ownerEffects(String step, UUID operation) {
        String key = operation + ":" + step;
        return step.startsWith("LEDGER")
                ? Databases.value("ledger", "SELECT count(*) FROM journal WHERE posting_key = ?", key)
                : Databases.value("wallet", "SELECT count(*) FROM command_receipt WHERE command_key = ?", key);
    }

    /** A client of a killed process sees its connection break, or gives up waiting. */
    private void sendAndAbandon(Supplier<Response> send) {
        CompletableFuture.supplyAsync(send, clients).exceptionally(lost -> null);
    }

    /** Stands in for the passage of the lease time. No financial column changes. */
    private static void expireLeases() {
        Databases.execute(
                "transactions",
                "UPDATE money_operation SET lease_expires_at = now(), next_attempt_at = now()"
                        + " WHERE status = 'PENDING' AND NOT recovery_blocked");
    }

    private static String facts(UUID operation) {
        return Databases.value(
                "transactions",
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?"
                        + " AND event_type IN ('MoneyOperationCommitted', 'MoneyOperationRejected')",
                operation);
    }

    private static String localStep(UUID operation) {
        return Databases.value("transactions", "SELECT status, step FROM money_operation WHERE id = ?", operation);
    }

    private static String reservationState(UUID operation) {
        return Databases.value(
                "transactions",
                "SELECT r.state FROM reservation r JOIN money_operation o ON o.reservation_id = r.reservation_id"
                        + " WHERE o.id = ?",
                operation);
    }

    /** Exactly one effect: one fact, at most one journal, no repeated movement, matching balances. */
    private void assertOneEffect(Intent intent, UUID operation) {
        assertThat(kernel.balance(intent.wallet())).isEqualTo(new Balance(intent.available(), intent.held()));
        kernel.assertReconciled(intent.wallet());
        assertThat(kernel.journalsFor(operation)).isLessThanOrEqualTo(1);
        assertThat(Databases.rows(
                        "wallet",
                        "SELECT kind FROM wallet_movement WHERE operation_id = ? GROUP BY kind HAVING count(*) > 1",
                        operation))
                .isEmpty();
        assertThat(facts(operation)).isEqualTo("1");
        // The same request, sent again by its client, replays the one operation.
        Response replay = intent.send().get();
        assertThat(replay.id("operationId")).isEqualTo(operation);
        assertThat(replay.text("status")).isEqualTo("SUCCEEDED");
        assertThat(facts(operation)).isEqualTo("1");
    }

    private static Response reconciliationRun(Kernel kernel, ConfigurableApplicationContext reconciliation) {
        Response run = kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body());
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        return run;
    }

    private Response recovery(String token, UUID operation, String action, Map<String, Object> body) {
        return kernel.post(
                kernel.transactionsUri(), token, "/v1/money/recovery/operations/" + operation + "/" + action, body);
    }

    @Test
    void aSagaOwnerKilledAtEveryRemoteStepRecoversEachOperationToOneEffect() {
        kernel.transactions.close();
        List<Interrupted> interrupted = new ArrayList<>();
        Intent blocked;
        UUID blockedOperation;
        try (ChildProcess saga = kernel.startTransactionsChild(PATIENT_SAGA_OWNER)) {
            blocked = decision(kernel, "win");
            kernel.walletLink.inject(Mode.CONFLICT, "/binding");
            blockedOperation = pending(blocked.send().get()).id("operationId");
            kernel.walletLink.heal();

            for (boolean afterOwner : new boolean[] {false, true}) {
                for (Boundary boundary : everyRemoteStep()) {
                    Intent intent = boundary.prepare().apply(kernel);
                    FaultProxy proxy = boundary.ledger() ? kernel.ledgerLink : kernel.walletLink;
                    String path = boundary.path().apply(intent.wallet());
                    Hold hold = afterOwner ? proxy.holdAfterOwnerAnswered(path) : proxy.holdBeforeDelivery(path);
                    sendAndAbandon(intent.send());
                    hold.awaitArrival();
                    interrupted.add(new Interrupted(
                            boundary.name() + (afterOwner ? " after owner commit" : " before delivery"),
                            boundary.step(),
                            afterOwner,
                            intent,
                            UUID.fromString(pendingOperation(intent.wallet()))));
                }
            }
            saga.kill();
        }
        // Held messages die with the process: none of them is delivered later.
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        Databases.awaitNoBusySession("transactions");

        assertThat(interrupted).hasSize(42);
        for (Interrupted each : interrupted) {
            assertThat(localStep(each.operation())).as(each.name()).isEqualTo("PENDING|" + each.step());
            assertThat(facts(each.operation())).as(each.name()).isEqualTo("0");
            // Verifying a wallet writes nothing at its owner.
            if (!each.step().equals("WALLET_VERIFY")) {
                assertThat(ownerEffects(each.step(), each.operation()))
                        .as(each.name())
                        .isEqualTo(each.ownerCommitted() ? "1" : "0");
            }
        }

        // Interrupted work is not drift: nothing is reported or frozen, and nothing passes.
        kernel.startTransactions("--ebenyra.recovery.enabled=false");
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = reconciliationRun(kernel, reconciliation);
            assertThat(run.text("status")).as(run.body().toString()).isEqualTo("INCONCLUSIVE");
            assertThat(run.body().get("discrepant").asInt()).isZero();
            assertThat(run.body().get("orphanAccounts").asInt()).isZero();
        }
        // An unknown reservation outcome still admits no decision.
        Interrupted unknownHold = interrupted.stream()
                .filter(each -> each.name().equals("reserve hold after owner commit"))
                .findFirst()
                .orElseThrow();
        UUID reservation = UUID.fromString(Databases.value(
                "transactions", "SELECT reservation_id FROM money_operation WHERE id = ?", unknownHold.operation()));
        Response early = kernel.cancel(CASINO, reservation, key());
        assertThat(early.text("code")).isEqualTo("RESERVATION_PENDING");

        kernel.transactions.close();
        expireLeases();
        kernel.startTransactions();
        for (Interrupted each : interrupted) {
            kernel.awaitStatus(each.intent().token(), each.operation(), "SUCCEEDED");
            assertOneEffect(each.intent(), each.operation());
            if (!each.step().equals("WALLET_VERIFY")) {
                assertThat(ownerEffects(each.step(), each.operation()))
                        .as(each.name())
                        .isEqualTo("1");
            }
            assertThat(Databases.value(
                            "transactions",
                            "SELECT lease_epoch > 1 FROM step_receipt WHERE operation_id = ? AND step = ?",
                            each.operation(),
                            each.step()))
                    .as("%s was recorded by the recovering process", each.name())
                    .isEqualTo("t");
        }

        // A blocked operation survives the kill unchanged and is resolved only by approval.
        assertThat(Databases.value(
                        "transactions",
                        "SELECT recovery_blocked, status, step FROM money_operation WHERE id = ?",
                        blockedOperation))
                .isEqualTo("t|PENDING|WALLET_BIND");
        UUID request = recovery(RECOVERY_MAKER, blockedOperation, "resume-requests", kernel.body("reason", "synthetic"))
                .id("requestId");
        assertThat(recovery(RECOVERY_CHECKER, blockedOperation, "resume-approvals", kernel.body("requestId", request))
                        .status())
                .isEqualTo(200);
        kernel.awaitStatus(blocked.token(), blockedOperation, "SUCCEEDED");
        assertOneEffect(blocked, blockedOperation);

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = reconciliationRun(kernel, reconciliation);
            assertThat(run.text("status")).as(run.body().toString()).isEqualTo("PASSED");
        }
    }

    @Test
    void aKillInsideALocalTransactionCommitsNothingOfIt() {
        kernel.transactions.close();
        Intent deposit;
        Intent win;
        Intent loss;
        UUID depositOperation;
        UUID winOperation;
        UUID lossOperation;
        UUID refusedOperation;
        UUID cancelledReservation;
        String cancelKey = key();
        UUID empty;
        List<Databases.Lock> locks = new ArrayList<>();
        try (ChildProcess saga = kernel.startTransactionsChild(
                "--ebenyra.recovery.enabled=false",
                "--ebenyra.downstream.read-timeout=300s",
                "--ebenyra.recovery.lease=700s",
                PATIENT_DATABASE)) {
            deposit = deposit(kernel);
            win = decision(kernel, "win");
            loss = decision(kernel, "loss");
            empty = kernel.openWallet();
            cancelledReservation = kernel.reserved(kernel.fundedWallet("100.00"), "10.00");

            // 1. The step is applied by its owner; the recording of the result has not begun.
            Hold posted = kernel.ledgerLink.holdAfterOwnerAnswered("/journals");
            sendAndAbandon(deposit.send());
            posted.awaitArrival();
            depositOperation = UUID.fromString(pendingOperation(deposit.wallet()));
            locks.add(Databases.lock(
                    "transactions", "SELECT 1 FROM money_operation WHERE id = '" + depositOperation + "' FOR UPDATE"));
            posted.release();
            Databases.awaitBlockedSessions("transactions", 1);

            // 2. Inside the finishing transaction, after the step is recorded, before the reservation.
            Hold captured = kernel.walletLink.holdAfterOwnerAnswered("/capture");
            sendAndAbandon(win.send());
            captured.awaitArrival();
            winOperation = UUID.fromString(pendingOperation(win.wallet()));
            locks.add(lockReservation(winOperation));
            captured.release();
            Databases.awaitBlockedSessions("transactions", 2);

            // 3. Inside the rejection transaction, before the reservation is closed.
            Hold refused = kernel.walletLink.holdAfterOwnerAnswered("/holds");
            sendAndAbandon(() -> kernel.reserve(CASINO, empty, "CASINO", "1.00", "refused-" + empty));
            refused.awaitArrival();
            refusedOperation = UUID.fromString(pendingOperation(empty));
            locks.add(lockReservation(refusedOperation));
            refused.release();
            Databases.awaitBlockedSessions("transactions", 3);

            // 4. Inside the intake transaction: the decision is not yet accepted.
            locks.add(Databases.lock(
                    "transactions",
                    "SELECT 1 FROM reservation WHERE reservation_id = '" + cancelledReservation + "' FOR UPDATE"));
            UUID reservationToCancel = cancelledReservation;
            sendAndAbandon(() -> kernel.cancel(CASINO, reservationToCancel, cancelKey));
            Databases.awaitBlockedSessions("transactions", 4);

            // 5. The last statement before the commit: the outbox fact. This lock stops every append,
            // so it comes last.
            Hold lossCaptured = kernel.walletLink.holdAfterOwnerAnswered("/capture");
            sendAndAbandon(loss.send());
            lossCaptured.awaitArrival();
            lossOperation = UUID.fromString(pendingOperation(loss.wallet()));
            locks.add(Databases.lock("transactions", "LOCK TABLE outbox_event IN SHARE MODE"));
            lossCaptured.release();
            Databases.awaitBlockedSessions("transactions", 5);

            saga.kill();
        } finally {
            locks.forEach(Databases.Lock::close);
        }
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        Databases.awaitNoBusySession("transactions");

        assertThat(localStep(depositOperation)).isEqualTo("PENDING|LEDGER_POST");
        assertThat(localStep(winOperation)).isEqualTo("PENDING|WALLET_CAPTURE");
        assertThat(localStep(lossOperation)).isEqualTo("PENDING|WALLET_CAPTURE");
        assertThat(localStep(refusedOperation)).isEqualTo("PENDING|WALLET_HOLD");
        assertThat(reservationState(winOperation)).isEqualTo("FINALIZE_PENDING");
        assertThat(reservationState(lossOperation)).isEqualTo("FINALIZE_PENDING");
        assertThat(reservationState(refusedOperation)).isEqualTo("RESERVE_PENDING");
        for (UUID operation : List.of(depositOperation, winOperation, lossOperation, refusedOperation)) {
            assertThat(facts(operation)).isEqualTo("0");
        }
        for (UUID operation : List.of(winOperation, lossOperation)) {
            assertThat(Databases.rows(
                            "transactions",
                            "SELECT step FROM step_receipt WHERE operation_id = ? AND step = 'WALLET_CAPTURE'",
                            operation))
                    .isEmpty();
        }
        // The interrupted intake left nothing behind.
        assertThat(Databases.value(
                        "transactions",
                        "SELECT state, (SELECT count(*) FROM money_operation WHERE idempotency_key = ?)"
                                + " FROM reservation WHERE reservation_id = ?",
                        cancelKey,
                        cancelledReservation))
                .isEqualTo("RESERVED|0");

        expireLeases();
        kernel.startTransactions();
        for (var each : List.of(
                Map.entry(deposit, depositOperation), Map.entry(win, winOperation), Map.entry(loss, lossOperation))) {
            kernel.awaitStatus(each.getKey().token(), each.getValue(), "SUCCEEDED");
            assertOneEffect(each.getKey(), each.getValue());
        }
        kernel.awaitStatus(CASINO, refusedOperation, "REJECTED");
        assertThat(reservationState(refusedOperation)).isEqualTo("RESERVE_REJECTED");
        assertThat(facts(refusedOperation)).isEqualTo("1");
        assertThat(kernel.balance(empty)).isEqualTo(new Balance("0.00", "0.00"));
        // The client of the interrupted intake sends it again: it is accepted exactly once.
        succeeded(kernel.cancel(CASINO, cancelledReservation, cancelKey));
        assertThat(Databases.value(
                        "transactions", "SELECT count(*) FROM money_operation WHERE idempotency_key = ?", cancelKey))
                .isEqualTo("1");
    }

    private static Databases.Lock lockReservation(UUID operation) {
        return Databases.lock(
                "transactions",
                "SELECT 1 FROM reservation WHERE reservation_id ="
                        + " (SELECT reservation_id FROM money_operation WHERE id = '" + operation
                        + "') FOR UPDATE");
    }

    /** The owner of an effect dies inside its own transaction; another instance takes over. */
    @ParameterizedTest
    @ValueSource(strings = {"wallet", "ledger"})
    void anOwnerKilledInsideItsOwnTransactionAppliesNothingAndTheRetryAppliesOnce(String owner) {
        UUID wallet = kernel.fundedWallet("100.00");
        boolean ledger = owner.equals("ledger");
        FaultProxy link = ledger ? kernel.ledgerLink : kernel.walletLink;
        String idempotencyKey = key();
        Supplier<Response> send = ledger
                ? () -> kernel.deposit(wallet, "5.00", idempotencyKey)
                : () -> kernel.reserve(CASINO, wallet, "CASINO", "5.00", idempotencyKey);
        String token = ledger ? CASHIER : CASINO;
        String step = ledger ? "LEDGER_POST" : "WALLET_HOLD";
        UUID operation;
        try (ChildProcess instance = kernel.startOwnerChild(owner, PATIENT_DATABASE)) {
            link.retarget(instance.uri());
            // Held until the owner is dead, then rolled back.
            Databases.Lock lock = Databases.lock(
                    owner,
                    ledger
                            ? "LOCK TABLE journal IN SHARE ROW EXCLUSIVE MODE"
                            : "SELECT 1 FROM wallet_account WHERE id = '" + wallet + "' FOR UPDATE");
            try {
                operation = pending(send.get()).id("operationId");
                Databases.awaitBlockedSessions(owner, 1);
                instance.kill();
            } finally {
                lock.close();
            }
        }
        Databases.awaitNoBusySession(owner);
        assertThat(ownerEffects(step, operation)).isEqualTo("0");

        try (ChildProcess restarted = kernel.startOwnerChild(owner)) {
            link.retarget(restarted.uri());
            kernel.awaitStatus(token, operation, "SUCCEEDED");
            assertThat(ownerEffects(step, operation)).isEqualTo("1");
            assertThat(send.get().id("operationId")).isEqualTo(operation);
            assertThat(facts(operation)).isEqualTo("1");
            link.retarget(Kernel.url(ledger ? kernel.ledger : kernel.wallet));
        }
        assertThat(kernel.balance(wallet))
                .isEqualTo(ledger ? new Balance("105.00", "0.00") : new Balance("95.00", "5.00"));
        kernel.assertReconciled(wallet);
    }
}
