package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.infrastructure.recoveryadmission.FenceCoordinator;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.JdbcAdmissionGate;
import com.ebenyra.infrastructure.recoveryadmission.JdbcGateView;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The recovery fence of the four services against the stand-in control plane, which they verify with
 * the code they run in production: an incident fences every service, no mutating path avoids the
 * fence, and an unreachable, untrusted or restored state keeps it closed.
 */
class RecoveryFenceIT {

    private static final List<String> SERVICES = List.of("wallet", "ledger", "transactions", "reconciliation");
    private static final String EPOCH = "Ebenyra-Recovery-Epoch";

    private static Kernel kernel;
    private static TestControlPlane control;
    private static ConfigurableApplicationContext reconciliation;

    @BeforeAll
    static void start() throws IOException {
        control = TestControlPlane.shared();
        kernel = new Kernel();
        reconciliation = kernel.startReconciliation();
        awaitGates(control.epoch(), "OPEN");
    }

    @AfterAll
    static void stop() {
        reconciliation.close();
        kernel.close();
    }

    @AfterEach
    void leaveTheEnvironmentOpen() {
        control.reachable(true);
        control.signWithUntrustedKey(false);
        control.sendOpenStateWithoutProof(false);
        control.ttl(3_000);
        reopen();
    }

    private static String gate(String service) {
        return Databases.value(service, "SELECT concat(epoch, '|', phase) FROM recovery_gate");
    }

    private static void awaitGates(long epoch, String phase) {
        for (String service : SERVICES) {
            Kernel.await(() -> gate(service), gate -> gate.equals(epoch + "|" + phase));
        }
    }

    /** The services that a deposit passes through, each with the monitor that decides what it admits. */
    private static Map<String, FenceMonitor> depositPath() {
        return Map.of(
                "wallet", kernel.wallet.getBean(FenceMonitor.class),
                "ledger", kernel.ledger.getBean(FenceMonitor.class),
                "transactions", kernel.transactions.getBean(FenceMonitor.class));
    }

    /** Whether a monitor holds a valid lease of this epoch that is OPEN and lets intake in. */
    private static boolean openWithIntake(FenceMonitor monitor, long epoch) {
        return monitor.lease()
                .filter(lease -> lease.epoch() == epoch)
                .map(lease -> lease.statement().phase().equals("OPEN")
                        && lease.statement().intake())
                .orElse(false);
    }

    /** Wallet, Ledger and Transactions each hold an OPEN lease of this epoch, which is what lets a deposit through. */
    private static void awaitLeasesOpen(long epoch) {
        depositPath().forEach((service, monitor) -> Kernel.await(() -> openWithIntake(monitor, epoch), open -> open));
    }

    /** Each of them holds a lease whose time-to-live is the one that the control plane now states. */
    private static void awaitLeaseTtl(long millis) {
        depositPath()
                .forEach((service, monitor) -> Kernel.await(
                        () -> monitor.lease()
                                .map(lease -> lease.statement().leaseTtlMillis())
                                .orElse(-1L),
                        ttl -> ttl == millis));
    }

    /** None of them holds a valid lease: each has run out at its own moment. */
    private static void awaitNoLeases() {
        depositPath()
                .forEach(
                        (service, monitor) -> Kernel.await(() -> monitor.lease().isPresent(), held -> !held));
    }

    /**
     * One deposit once the leases are open, under a key of its own and not a new one per attempt: a 202 is a legitimate
     * answer that the operation is pending, and it is waited for, not asked again.
     */
    private static void depositOnceWhenOpen(UUID wallet) {
        awaitLeasesOpen(control.epoch());
        Response deposit = kernel.deposit(wallet, "1.00", Kernel.key());
        assertThat(deposit.status()).as(deposit.body().toString()).isIn(200, 202);
        if (deposit.status() == 202) {
            kernel.awaitStatus(Kernel.CASHIER, deposit.id("operationId"), "SUCCEEDED");
        }
    }

    /** The two authorities approve; the gates open and intake opens. */
    private static void reopen() {
        control.reopen();
        awaitGates(control.epoch(), "OPEN");
        depositOnceWhenOpen(kernel.openWallet());
    }

    /**
     * A funded wallet. A transition of a gate can last a moment after the gates show open, so a
     * deposit that is still pending is waited for rather than assumed lost.
     */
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

    private static void incident() {
        control.incident();
        awaitGates(control.epoch(), "FENCED");
    }

    private static Map<String, Object> command(String commandKey) {
        return kernel.body(
                "commandKey", commandKey, "operationId", UUID.randomUUID(), "intentHash", Kernel.SYNTHETIC_INTENT);
    }

    private static Response walletPost(
            UUID wallet, String path, Map<String, Object> body, Map<String, String> headers) {
        return kernel.post(
                Kernel.url(kernel.wallet), Kernel.TRANSACTIONS, "/internal/v1/wallets/" + wallet + path, body, headers);
    }

    private static Map<String, String> epoch(long value) {
        return Map.of(EPOCH, Long.toString(value));
    }

    private static Map<String, Object> hold(String key, UUID hold) {
        Map<String, Object> body = command(key);
        body.put("holdId", hold);
        body.put("amount", "1.00");
        body.put("currency", "XTS");
        return body;
    }

    private static void assertRefused(Response response, int status, String... codes) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).isIn((Object[]) codes);
    }

    // ---- An incident fences everything ----

    @Test
    void incidentFencesAllAndIntakeReturns503() {
        UUID wallet = funded("50.00");
        Kernel.Balance before = kernel.balance(wallet);
        long operations =
                kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet);

        incident();

        assertRefused(kernel.deposit(wallet, "1.00", Kernel.key()), 503, "RECOVERY_IN_PROGRESS");
        assertRefused(
                kernel.post(
                        Kernel.url(kernel.wallet),
                        Kernel.PLAYER_ACCOUNT,
                        "/internal/v1/wallets",
                        kernel.body("playerRef", UUID.randomUUID(), "currency", "XTS")),
                503,
                "RECOVERY_IN_PROGRESS");
        assertRefused(
                walletPost(
                        wallet,
                        "/holds",
                        hold("fenced-" + UUID.randomUUID(), UUID.randomUUID()),
                        epoch(control.epoch())),
                503,
                "RECOVERY_IN_PROGRESS");
        assertThat(kernel.balance(wallet)).isEqualTo(before);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet))
                .isEqualTo(operations);

        // Reading, reconciling and freezing are never refused for the phase.
        assertThat(kernel.get(
                                Kernel.url(kernel.wallet),
                                Kernel.TRANSACTIONS,
                                "/internal/v1/wallets/" + wallet + kernel.scopeQuery())
                        .status())
                .isEqualTo(200);
        Response run = kernel.post(
                Kernel.url(reconciliation),
                Kernel.OPERATIONS,
                "/v1/reconciliation/runs",
                Map.of("tenantId", kernel.tenant, "bookId", kernel.book));
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        Response freeze = kernel.post(
                Kernel.url(kernel.wallet),
                Kernel.RECONCILIATION_FREEZE,
                "/internal/v1/wallets/" + wallet + "/freeze",
                kernel.body("reason", "fence test"));
        assertThat(freeze.status()).as(freeze.body().toString()).isLessThan(300);

        reopen();
        assertThat(kernel.deposit(kernel.openWallet(), "2.00", Kernel.key()).status())
                .isEqualTo(200);
    }

    @Test
    void missingHeaderRefused() {
        UUID wallet = funded("20.00");

        Response refused =
                walletPost(wallet, "/holds", hold("missing-" + UUID.randomUUID(), UUID.randomUUID()), Map.of());

        assertRefused(refused, 400, "RECOVERY_EPOCH_REQUIRED");
        assertRefused(
                walletPost(
                        wallet, "/holds", hold("garbled-" + UUID.randomUUID(), UUID.randomUUID()), Map.of(EPOCH, "x")),
                400,
                "RECOVERY_EPOCH_REQUIRED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("20.00", "0.00"));
    }

    @Test
    void staleEpochHeaderRefused() {
        UUID wallet = funded("20.00");
        long current = control.epoch();

        for (long other : List.of(current - 1, current + 1)) {
            assertRefused(
                    walletPost(wallet, "/holds", hold("stale-" + UUID.randomUUID(), UUID.randomUUID()), epoch(other)),
                    503,
                    "RECOVERY_EPOCH_MISMATCH");
        }

        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("20.00", "0.00"));
        assertThat(walletPost(wallet, "/holds", hold("current-" + UUID.randomUUID(), UUID.randomUUID()), epoch(current))
                        .status())
                .isEqualTo(200);
    }

    // ---- No mutating endpoint avoids the fence ----

    private record Attempt(String name, Supplier<Response> send) {}

    @Test
    void directOwnerCallWhileFencedRefused() {
        UUID wallet = funded("100.00");
        UUID held = UUID.randomUUID();
        assertThat(walletPost(wallet, "/holds", hold("setup-" + held, held), epoch(control.epoch()))
                        .status())
                .isEqualTo(200);
        UUID reservation = kernel.reserved(wallet, "5.00");
        UUID withdrawal = Kernel.succeeded(
                        kernel.reserve(Kernel.CASHIER, wallet, "CASHIER_WITHDRAWAL", "4.00", Kernel.key()))
                .id("reservationId");
        // A settled win of the reversing credential, which only that credential may reverse.
        UUID settled = Kernel.succeeded(kernel.reserve(Kernel.REVERSER, wallet, "CASINO", "1.00", Kernel.key()))
                .id("reservationId");
        UUID deposited = Kernel.succeeded(kernel.win(Kernel.REVERSER, settled, "2.00", Kernel.key()))
                .id("operationId");
        UUID operation = UUID.randomUUID();
        UUID journal = UUID.randomUUID();
        List<Map<String, String>> lines = List.of(
                Map.of("account", "SYNTHETIC_FUNDING_CLEARING", "accountRef", "", "side", "D", "amount", "1.00"),
                Map.of(
                        "account",
                        "PLAYER_CASH_LIABILITY",
                        "accountRef",
                        wallet.toString(),
                        "side",
                        "C",
                        "amount",
                        "1.00"));

        incident();
        long fenced = control.epoch();
        Map<String, String> header = epoch(fenced);
        Map<String, Object> capture = command("capture-" + operation);
        capture.put("journalId", journal);
        capture.put("capture", "1.00");
        capture.put("release", "0.00");
        capture.put("credit", "0.00");
        capture.put("currency", "XTS");
        Map<String, Object> credit = command("credit-" + operation);
        credit.put("journalId", journal);
        credit.put("amount", "1.00");
        credit.put("currency", "XTS");
        Map<String, Object> post = kernel.body(
                "postingKey",
                "fenced-" + operation,
                "operationId",
                operation,
                "currency",
                "XTS",
                "lines",
                lines,
                "intentHash",
                Kernel.SYNTHETIC_INTENT);
        String money = "/v1/money/recovery";
        List<Attempt> attempts = new ArrayList<>(List.of(
                new Attempt(
                        "open wallet",
                        () -> kernel.post(
                                Kernel.url(kernel.wallet),
                                Kernel.PLAYER_ACCOUNT,
                                "/internal/v1/wallets",
                                kernel.body("playerRef", UUID.randomUUID(), "currency", "XTS"),
                                header)),
                new Attempt(
                        "hold", () -> walletPost(wallet, "/holds", hold("f1-" + operation, UUID.randomUUID()), header)),
                new Attempt("capture", () -> walletPost(wallet, "/holds/" + held + "/capture", capture, header)),
                new Attempt(
                        "release",
                        () -> walletPost(wallet, "/holds/" + held + "/release", command("f2-" + operation), header)),
                new Attempt(
                        "binding",
                        () -> walletPost(wallet, "/holds/" + held + "/binding", command("f3-" + operation), header)),
                new Attempt("credit", () -> walletPost(wallet, "/credits", credit, header)),
                new Attempt(
                        "unfreeze request",
                        () -> kernel.post(
                                Kernel.url(kernel.wallet),
                                Kernel.RELEASE_MAKER,
                                "/internal/v1/wallets/" + wallet + "/unfreeze-requests",
                                kernel.body("reason", "fence test"))),
                new Attempt(
                        "unfreeze approval",
                        () -> kernel.post(
                                Kernel.url(kernel.wallet),
                                Kernel.RELEASE_CHECKER,
                                "/internal/v1/wallets/" + wallet + "/unfreeze-approvals",
                                kernel.body("requestId", UUID.randomUUID()))),
                new Attempt(
                        "post journal",
                        () -> kernel.post(
                                Kernel.url(kernel.ledger), Kernel.TRANSACTIONS, "/internal/v1/journals", post, header)),
                new Attempt(
                        "reverse journal",
                        () -> kernel.post(
                                Kernel.url(kernel.ledger),
                                Kernel.TRANSACTIONS,
                                "/internal/v1/journals/" + journal + "/reversal",
                                kernel.body(
                                        "postingKey",
                                        "r-" + operation,
                                        "operationId",
                                        operation,
                                        "intentHash",
                                        Kernel.SYNTHETIC_INTENT),
                                header)),
                new Attempt("deposit", () -> kernel.deposit(wallet, "1.00", Kernel.key())),
                new Attempt("reserve", () -> kernel.reserve(Kernel.CASINO, wallet, "CASINO", "1.00", Kernel.key())),
                new Attempt("win", () -> kernel.win(Kernel.CASINO, reservation, "2.00", Kernel.key())),
                new Attempt("loss", () -> kernel.loss(Kernel.CASINO, reservation, "5.00", Kernel.key())),
                new Attempt("cancel", () -> kernel.cancel(Kernel.CASINO, reservation, Kernel.key())),
                new Attempt("payout", () -> kernel.payout(withdrawal, Kernel.key())),
                new Attempt("reverse", () -> kernel.reverse(Kernel.REVERSER, deposited, Kernel.key())),
                new Attempt(
                        "resume request",
                        () -> kernel.post(
                                kernel.transactionsUri(),
                                Kernel.RECOVERY_MAKER,
                                money + "/operations/" + UUID.randomUUID() + "/resume-requests",
                                kernel.body("reason", "fence test"))),
                new Attempt(
                        "resume approval",
                        () -> kernel.post(
                                kernel.transactionsUri(),
                                Kernel.RECOVERY_CHECKER,
                                money + "/operations/" + UUID.randomUUID() + "/resume-approvals",
                                kernel.body("requestId", UUID.randomUUID())))));

        Map<String, Integer> statuses = new LinkedHashMap<>();
        for (Attempt attempt : attempts) {
            statuses.put(attempt.name(), attempt.send().get().status());
        }

        // Every mutating endpoint is refused, none is hidden behind another answer.
        statuses.forEach((name, status) -> assertThat(status).as(name).isEqualTo(503));
        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("91.00", "10.00"));
        assertThat(kernel.count("ledger", "SELECT count(*) FROM journal WHERE posting_key = ?", "fenced-" + operation))
                .isZero();
    }

    @Test
    void aRuntimeRoleCannotInsertWithoutAdmission() {
        incident();

        for (String sql : List.of(
                "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency) VALUES (gen_random_uuid(),"
                        + " gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'XTS')")) {
            assertThatThrownBy(() -> raw("wallet", "wallet_app", null, sql))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("RECOVERY_NOT_ADMITTED");
            // Admitted in the epoch of the fenced gate, as a regular write: the gate is not open.
            assertThatThrownBy(() -> raw("wallet", "wallet_app", "REGULAR", sql))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("RECOVERY_IN_PROGRESS");
        }
        assertThatThrownBy(() -> raw(
                        "ledger",
                        "ledger_app",
                        null,
                        "INSERT INTO journal (id, tenant_id, book_id, posting_key, payload_hash, operation_id, currency,"
                                + " intent_hash) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'x',"
                                + " repeat('0', 64), gen_random_uuid(), 'XTS', repeat('0', 64))"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("RECOVERY_NOT_ADMITTED");
        // Review of the fence (M2): recording the outcome of a step never creates an operation or a
        // reservation, and a freeze never creates a wallet.
        assertThatThrownBy(() -> raw(
                        "wallet",
                        "wallet_app",
                        "FREEZE",
                        "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency) VALUES"
                                + " (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                + " 'XTS')"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> raw(
                        "transactions",
                        "transactions_app",
                        "RECORD",
                        "INSERT INTO money_operation (id, tenant_id, book_id, caller, type, idempotency_key,"
                                + " payload_hash, wallet_id, currency, amount_minor, step, status, lease_expires_at,"
                                + " identity_version) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                + " 'x', 'DEPOSIT', 'k', repeat('0', 64), gen_random_uuid(), 'XTS', 1,"
                                + " 'WALLET_VERIFY', 'PENDING', now() + interval '1 day', 1)"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> raw(
                        "transactions",
                        "transactions_app",
                        "RECORD",
                        "INSERT INTO reservation (reservation_id, tenant_id, book_id, caller, wallet_id, product, currency,"
                                + " amount_minor, state) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                + " 'x', gen_random_uuid(), 'CASINO', 'XTS', 1, 'RESERVE_PENDING')"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> raw(
                        "reconciliation",
                        "reconciliation_app",
                        null,
                        "INSERT INTO reconciliation_run (id, tenant_id, book_id, requested_by, status) VALUES"
                                + " (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'x', 'RUNNING')"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("RECOVERY_NOT_ADMITTED");
    }

    /** One statement as the runtime role, optionally with the admission of the given mode. */
    private static void raw(String service, String role, String mode, String sql) throws SQLException {
        try (Connection connection = Kernel.connect(service, role)) {
            connection.setAutoCommit(false);
            if (mode != null) {
                Kernel.admit(connection, mode);
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            connection.commit();
        }
    }

    // ---- The database gate is no wider than the application gate (third review, M4) ----

    @Test
    void aReassertionCannotCreateAnOperationAReservationAWalletOrAReleaseRequest() {
        UUID wallet = funded("20.00");
        String operation = "INSERT INTO money_operation (id, tenant_id, book_id, caller, type, idempotency_key,"
                + " payload_hash, wallet_id, currency, amount_minor, step, status, lease_expires_at,"
                + " identity_version) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                + " 'x', 'DEPOSIT', 'k', repeat('0', 64), gen_random_uuid(), 'XTS', 1,"
                + " 'WALLET_VERIFY', 'PENDING', now() + interval '1 day', 1)";
        assertThatThrownBy(() -> raw("transactions", "transactions_app", "REASSERT:REASSERTING", operation))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> raw(
                        "transactions",
                        "transactions_app",
                        "REASSERT:REASSERTING",
                        "INSERT INTO reservation (reservation_id, tenant_id, book_id, caller, wallet_id, product,"
                                + " currency, amount_minor, state) VALUES (gen_random_uuid(), gen_random_uuid(),"
                                + " gen_random_uuid(), 'x', gen_random_uuid(), 'CASINO', 'XTS', 1, 'RESERVE_PENDING')"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> raw(
                        "wallet",
                        "wallet_app",
                        "REASSERT:REASSERTING",
                        "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency) VALUES"
                                + " (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                + " 'XTS')"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> raw(
                        "wallet",
                        "wallet_app",
                        "REASSERT:REASSERTING",
                        "INSERT INTO unfreeze_request (id, tenant_id, book_id, wallet_id, freeze_sequence,"
                                + " requested_by, reason) VALUES (gen_random_uuid(), gen_random_uuid(),"
                                + " gen_random_uuid(), '" + wallet + "', 1, 'x', 'y')"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("may not change");
    }

    @Test
    void aFreezeCanChangeNothingButTheFreeze() {
        UUID wallet = funded("20.00");
        for (String change : List.of(
                "available_minor = available_minor + 1",
                "held_minor = held_minor + 1",
                "player_ref = gen_random_uuid()")) {
            assertThatThrownBy(() -> raw(
                            "wallet",
                            "wallet_app",
                            "FREEZE",
                            "UPDATE wallet_account SET " + change + " WHERE id = '" + wallet + "'"))
                    .as(change)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("a freeze changes only");
        }
    }

    @Test
    void aQuarantineIsAdmittedByTheDatabaseOnlyWhileTheLeaseIsReconciling() throws SQLException {
        String insert = "INSERT INTO recovery_quarantine (finding_id, incident_id, epoch, category, subject,"
                + " expected_operation_id, intent_hash) VALUES ('f-' || gen_random_uuid(), gen_random_uuid(), 1,"
                + " 'OPERATION', gen_random_uuid(), gen_random_uuid(), repeat('a', 64))";
        for (String phase : List.of("OPEN", "REASSERTING", "FENCED")) {
            assertThatThrownBy(() -> raw("transactions", "transactions_app", "QUARANTINE:" + phase, insert))
                    .as(phase)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("RECOVERY_IN_PROGRESS");
        }
        try (Connection connection = Kernel.connect("transactions", "transactions_app")) {
            connection.setAutoCommit(false);
            Kernel.admit(connection, "QUARANTINE:RECONCILING");
            try (Statement statement = connection.createStatement()) {
                statement.execute(insert);
            }
            connection.rollback();
        }
    }

    // ---- The gate row cannot be trusted either ----

    @Test
    void forgedOpenGateRowStaysFenced() throws SQLException {
        UUID wallet = funded("20.00");
        incident();
        long fenced = control.epoch();
        control.reachable(false);

        // The runtime role cannot write the gate at all (DatabasePrivilegesIT). The gate role, whose credential a
        // compromised service process would hold, writes an open gate row with a digest of its own.
        try (Connection connection = Kernel.connect("wallet", "wallet_gate")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                // The head stays what it is: a gate never goes back to an earlier one, forged or not.
                statement.execute("INSERT INTO recovery_gate_event (epoch, phase, authorization_digest, control_head)"
                        + " SELECT epoch, 'OPEN', repeat('a', 64), control_head FROM recovery_gate");
                statement.execute("UPDATE recovery_gate SET phase = 'OPEN', authorization_digest = repeat('a', 64)");
            }
            connection.commit();
        }
        assertThat(gate("wallet")).isEqualTo(fenced + "|OPEN");

        // No lease and no matching authorization: the forged row admits nothing.
        assertRefused(
                walletPost(wallet, "/holds", hold("forged-" + UUID.randomUUID(), UUID.randomUUID()), epoch(fenced)),
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                "RECOVERY_IN_PROGRESS");
        control.reachable(true);
        assertRefused(
                walletPost(wallet, "/holds", hold("forged-" + UUID.randomUUID(), UUID.randomUUID()), epoch(fenced)),
                503,
                "RECOVERY_IN_PROGRESS",
                "RECOVERY_FENCE_UNAVAILABLE");
        // The service rewrites the row from the lease.
        Kernel.await(() -> gate("wallet"), gate -> gate.equals(fenced + "|FENCED"));
        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("20.00", "0.00"));
    }

    private record Standalone(FenceMonitor monitor, TransactionTemplate transaction, JdbcAdmissionGate gate) {}

    /** A monitor and a gate on the database of one service, with no coordinator to repair anything. */
    private static Standalone standalone(String service) {
        DriverManagerDataSource database =
                new DriverManagerDataSource(Kernel.jdbcUrl(service), service + "_app", service + "-app-synthetic");
        JdbcClient jdbc = JdbcClient.create(database);
        FenceMonitor monitor = FenceSupport.monitor(service, new JdbcGateView(jdbc));
        return new Standalone(
                monitor,
                new TransactionTemplate(new DataSourceTransactionManager(database)),
                new JdbcAdmissionGate(jdbc, monitor));
    }

    @Test
    void restoredOlderGateIsFenced() throws SQLException {
        long before = control.epoch();
        Databases.dump("wallet");
        incident();
        reopen();
        long current = control.epoch();
        assertThat(current).isGreaterThan(before);

        // Nothing repairs the gate while the coordinator of the running service is stopped.
        FenceCoordinator coordinator = kernel.wallet.getBean(FenceCoordinator.class);
        coordinator.stop();
        try {
            Databases.dropAndRestore("wallet");
            assertThat(gate("wallet")).isEqualTo(before + "|OPEN");
            Standalone wallet = standalone("wallet");
            assertThat(wallet.monitor().lease()).isPresent();
            assertThat(wallet.monitor().lease().orElseThrow().epoch()).isEqualTo(current);

            // The restored row is open, but of an epoch that the lease no longer holds.
            assertThatThrownBy(() -> wallet.transaction()
                            .executeWithoutResult(status -> wallet.gate().admit(AdmissionMode.REGULAR)))
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH"));
            // So does the database, whatever the application says.
            assertThatThrownBy(() -> {
                        try (Connection connection = Kernel.connect("wallet", "wallet_app")) {
                            connection.setAutoCommit(false);
                            try (Statement statement = connection.createStatement()) {
                                statement.execute(
                                        "SELECT set_config('ebenyra.admission', '" + current + ":REGULAR', true)");
                                statement.execute(
                                        "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency)"
                                                + " VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                                + " gen_random_uuid(), 'XTS')");
                            }
                        }
                    })
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("RECOVERY_NOT_ADMITTED");
        } finally {
            coordinator.start();
        }
        Kernel.await(() -> gate("wallet"), gate -> gate.equals(current + "|OPEN"));
    }

    // ---- Nothing is trusted that cannot be verified ----

    @Test
    void controlPlaneUnavailableFencesAfterTtl() {
        UUID wallet = funded("20.00");
        control.ttl(1_500);
        // The new time-to-live reaches the services with their next lease: wait for it where it is held.
        awaitLeaseTtl(1_500);
        depositOnceWhenOpen(wallet);

        control.reachable(false);

        // The wallet has run out of lease: one hold under one key, which it refuses for that reason.
        awaitNoLeases();
        Response refused = walletPost(
                wallet, "/holds", hold("down-" + UUID.randomUUID(), UUID.randomUUID()), epoch(control.epoch()));
        assertRefused(refused, 503, "RECOVERY_FENCE_UNAVAILABLE");
        // Each service runs out at its own moment, so intake follows within one more lease time.
        Response intake = kernel.deposit(wallet, "1.00", Kernel.key());
        assertRefused(intake, 503, "RECOVERY_FENCE_UNAVAILABLE");
        // The gate of the database is not what refused: the lease ran out.
        assertThat(gate("wallet")).isEqualTo(control.epoch() + "|OPEN");

        control.reachable(true);
        depositOnceWhenOpen(wallet);
    }

    @Test
    void controlPlaneUntrustedKeyFences() {
        UUID wallet = funded("20.00");

        control.signWithUntrustedKey(true);

        // Each service notices at its own next request for a lease and loses the one that it held.
        awaitNoLeases();
        assertThat(kernel.deposit(wallet, "1.00", Kernel.key()).status()).isEqualTo(503);
        Response refused = walletPost(
                wallet, "/holds", hold("untrusted-" + UUID.randomUUID(), UUID.randomUUID()), epoch(control.epoch()));
        assertRefused(refused, 503, "RECOVERY_FENCE_UNAVAILABLE");
        control.signWithUntrustedKey(false);
        depositOnceWhenOpen(wallet);
    }

    @Test
    void anOpenStateWithoutItsProofFences() {
        UUID wallet = funded("20.00");

        control.sendOpenStateWithoutProof(true);

        awaitNoLeases();
        Response refused = kernel.deposit(wallet, "1.00", Kernel.key());
        assertThat(refused.status()).as(refused.body().toString()).isEqualTo(503);
        control.sendOpenStateWithoutProof(false);
        depositOnceWhenOpen(wallet);
    }

    @Test
    void fenceSurvivesRestart() {
        UUID wallet = funded("5.00");
        incident();
        long fenced = control.epoch();
        control.reachable(false);

        try (ChildProcess restarted = kernel.startOwnerChild("wallet")) {
            // The new process knows nothing but its database and its configuration.
            assertThat(gate("wallet")).isEqualTo(fenced + "|FENCED");
            Response refused = kernel.post(
                    restarted.uri(),
                    Kernel.TRANSACTIONS,
                    "/internal/v1/wallets/" + wallet + "/holds",
                    hold("restart-" + UUID.randomUUID(), UUID.randomUUID()),
                    epoch(fenced));
            assertRefused(refused, 503, "RECOVERY_FENCE_UNAVAILABLE");

            // Reaching the control plane again does not open it: the incident is still on.
            control.reachable(true);
            Kernel.await(() -> control.reported("wallet"), report -> report != null && report.gateEpoch() == fenced);
            Response waiting = Kernel.await(
                    () -> kernel.post(
                            restarted.uri(),
                            Kernel.TRANSACTIONS,
                            "/internal/v1/wallets/" + wallet + "/holds",
                            hold("restart-" + UUID.randomUUID(), UUID.randomUUID()),
                            epoch(fenced)),
                    response -> "RECOVERY_IN_PROGRESS".equals(response.text("code")));
            assertRefused(waiting, 503, "RECOVERY_IN_PROGRESS");
            assertThat(gate("wallet")).isEqualTo(fenced + "|FENCED");
        }
    }

    // ---- Races that are decided by order, not by luck ----

    /** A fence on the database of one service that has a coordinator of its own. */
    private record Racer(
            FenceMonitor monitor,
            TransactionTemplate transaction,
            JdbcAdmissionGate gate,
            FenceCoordinator coordinator) {}

    /**
     * Like the stand-alone fence above, with a coordinator. The five seconds that the role allows a transaction
     * are not what these tests examine, so a slow machine must not abort them.
     */
    private static Racer racer(String service) {
        DriverManagerDataSource database =
                new DriverManagerDataSource(Kernel.jdbcUrl(service), service + "_app", service + "-app-synthetic");
        Properties patient = new Properties();
        patient.setProperty("options", "-c transaction_timeout=60000");
        database.setConnectionProperties(patient);
        JdbcClient jdbc = JdbcClient.create(database);
        FenceMonitor monitor = FenceSupport.monitor(service, new JdbcGateView(jdbc));
        DataSourceTransactionManager manager = new DataSourceTransactionManager(database);
        // The coordinator moves the gate through the gate role, as a service does through its own pool.
        DriverManagerDataSource gateDatabase =
                new DriverManagerDataSource(Kernel.jdbcUrl(service), service + "_gate", service + "-gate-synthetic");
        gateDatabase.setConnectionProperties(patient);
        return new Racer(
                monitor,
                new TransactionTemplate(manager),
                new JdbcAdmissionGate(jdbc, monitor),
                new FenceCoordinator(
                        monitor,
                        JdbcClient.create(gateDatabase),
                        new DataSourceTransactionManager(gateDatabase),
                        FenceSupport.properties(service)));
    }

    /** Waits until a session of the database is blocked on a lock in the update of the gate row. */
    private static void awaitGateUpdateBlocked(String database) throws SQLException, InterruptedException {
        String blocked = "SELECT count(*) FROM pg_stat_activity WHERE datname = ? AND wait_event_type = 'Lock'"
                + " AND pid <> pg_backend_pid() AND query LIKE '%UPDATE recovery_gate SET%'";
        try (Connection administrator = Kernel.administrator();
                PreparedStatement statement = administrator.prepareStatement(blocked)) {
            statement.setString(1, database);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < deadline) {
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    if (rows.getLong(1) > 0) {
                        return;
                    }
                }
                Thread.sleep(50);
            }
        }
        throw new AssertionError("The change of the gate was not waiting for the admitted transaction");
    }

    @Test
    void aChangeOfTheGateWaitsForATransactionThatWasAdmittedBefore() throws Exception {
        long before = control.epoch();
        FenceCoordinator running = kernel.wallet.getBean(FenceCoordinator.class);
        // Only the coordinator of this test moves the gate of the wallet meanwhile.
        running.stop();
        ExecutorService threads = Executors.newFixedThreadPool(2);
        CountDownLatch admitted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Racer racer = racer("wallet");
            assertThat(racer.monitor().lease()).isPresent();
            Future<?> holder = threads.submit(() -> racer.transaction().executeWithoutResult(status -> {
                racer.gate().admit(AdmissionMode.REGULAR);
                admitted.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(admitted.await(15, TimeUnit.SECONDS)).isTrue();

            // An incident starts and the service learns of it with a new lease.
            control.incident();
            Future<?> change = threads.submit(racer.coordinator()::tick);
            awaitGateUpdateBlocked("db_wallet");

            // The change is queued behind the admitted transaction: nothing of it is committed.
            assertThat(gate("wallet")).isEqualTo(before + "|OPEN");
            assertThat(change.isDone()).isFalse();
            assertThat(holder.isDone()).isFalse();

            release.countDown();
            holder.get(15, TimeUnit.SECONDS);
            change.get(15, TimeUnit.SECONDS);
            assertThat(gate("wallet")).isEqualTo(control.epoch() + "|FENCED");
        } finally {
            release.countDown();
            threads.shutdownNow();
            running.start();
        }
    }

    @Test
    void aLeaseThatIsStillValidDoesNotAdmitOnAGateOfAnotherEpoch() {
        // The lease outlives the change of the gate by far, so only the gate can refuse.
        control.ttl(10_000);
        Racer racer = racer("wallet");
        long leased = racer.monitor().lease().orElseThrow().epoch();
        assertThat(leased).isEqualTo(control.epoch());
        racer.transaction().executeWithoutResult(status -> racer.gate().admit(AdmissionMode.REGULAR));

        incident();
        reopen();
        assertThat(control.epoch()).isGreaterThan(leased);

        // The monitor has not asked again: its lease is valid and of the old epoch. The gate row that the
        // transaction reads is of the new one.
        assertThat(racer.monitor().lease().orElseThrow().epoch()).isEqualTo(leased);
        assertThatThrownBy(() -> racer.transaction()
                        .executeWithoutResult(status -> racer.gate().admit(AdmissionMode.REGULAR)))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH"));
    }

    // ---- The gate never goes back ----

    private static void writeGate(String role, String eventSql, String updateSql) throws SQLException {
        try (Connection connection = Kernel.connect("wallet", role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(eventSql);
                statement.execute(updateSql);
            }
            connection.commit();
        }
    }

    @Test
    void theDatabaseRefusesAGateThatGoesBackToAnEarlierControlHead() {
        String head = "'1:" + "0".repeat(64) + "'";
        for (String role : List.of("wallet_gate", "wallet_owner")) {
            assertThatThrownBy(() -> writeGate(
                            role,
                            "INSERT INTO recovery_gate_event (epoch, phase, authorization_digest, control_head)"
                                    + " SELECT epoch, phase, authorization_digest, " + head + " FROM recovery_gate",
                            "UPDATE recovery_gate SET control_head = " + head))
                    .as(role)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("never goes back");
            assertThatThrownBy(() -> writeGate(
                            role,
                            "INSERT INTO recovery_gate_event (epoch, phase, authorization_digest, control_head)"
                                    + " SELECT epoch, phase, authorization_digest, 'x' FROM recovery_gate",
                            "UPDATE recovery_gate SET control_head = 'x'"))
                    .as(role)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("<sequence>:<digest>");
        }
    }

    @Test
    void aLeaseBehindTheGateIsNotFollowedAndLeavesTheServiceFenced() throws SQLException {
        FenceCoordinator running = kernel.wallet.getBean(FenceCoordinator.class);
        running.stop();
        long ahead = control.headSequence() + 1_000;
        try {
            // The gate has followed a control head that is later than the one the control plane states now.
            String head = "'" + ahead + ":" + "0".repeat(64) + "'";
            writeGate(
                    "wallet_owner",
                    "INSERT INTO recovery_gate_event (epoch, phase, authorization_digest, control_head)"
                            + " SELECT epoch, phase, authorization_digest, " + head + " FROM recovery_gate",
                    "UPDATE recovery_gate SET control_head = " + head);
            String gateBefore = gate("wallet");
            Racer racer = racer("wallet");
            assertThat(racer.monitor().lease()).isPresent();

            racer.coordinator().tick();

            assertThat(racer.monitor().lease()).as("the lease is removed").isEmpty();
            assertThat(gate("wallet")).isEqualTo(gateBefore);
            assertThat(Databases.value("wallet", "SELECT split_part(control_head, ':', 1) FROM recovery_gate"))
                    .isEqualTo(Long.toString(ahead));

            // Once the control plane is at that head again, the same state is followed.
            control.headSequenceAtLeast(ahead);
            racer.coordinator().tick();
            assertThat(racer.monitor().lease()).isPresent();
        } finally {
            control.headSequenceAtLeast(ahead);
            running.start();
        }
    }
}
