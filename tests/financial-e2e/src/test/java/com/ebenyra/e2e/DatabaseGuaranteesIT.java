package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.platform.core.FenceTimeouts;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Invariants the databases enforce even if application code is wrong. */
class DatabaseGuaranteesIT {

    private static Kernel kernel;
    private static UUID wallet;

    @BeforeAll
    static void startServices() throws IOException {
        kernel = new Kernel();
        wallet = kernel.fundedWallet("100.00");
        Kernel.succeeded(kernel.win(Kernel.CASINO, kernel.reserved(wallet, "10.00"), "20.00", Kernel.key()));
    }

    @AfterAll
    static void stopServices() {
        kernel.close();
    }

    private static void execute(String database, String role, String... statements) throws SQLException {
        try (Connection connection = Kernel.connect(database, role)) {
            connection.setAutoCommit(false);
            Kernel.admit(connection, "REGULAR");
            try (Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    statement.execute(sql);
                }
            }
            connection.commit();
        }
    }

    private static void assertRejected(String database, String role, String message, String... statements) {
        assertThatThrownBy(() -> execute(database, role, statements))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    @Test
    void noServiceRoleCanConnectToAnotherServiceDatabase() {
        List<String> services = List.of("wallet", "ledger", "transactions", "reconciliation");
        for (String owner : services) {
            for (String database : services) {
                for (String role : List.of(owner + "_app", owner + "_owner")) {
                    if (!owner.equals(database)) {
                        assertThatThrownBy(() -> Kernel.connect(database, role).close())
                                .as("%s must not reach db_%s", role, database)
                                .isInstanceOf(SQLException.class)
                                .hasMessageContaining("permission denied");
                    }
                }
            }
        }
    }

    /** The same as a use case would write, without the admission that a use case gives first. */
    private static void executeWithoutAdmission(String database, String role, String sql) throws SQLException {
        try (Connection connection = Kernel.connect(database, role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            connection.commit();
        }
    }

    @Test
    void insertWithoutAdmissionRefusedByDatabase() {
        String wallet = "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency) VALUES"
                + " (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'XTS')";
        // Neither the runtime role nor the owner may change a financial table without admission.
        for (String role : List.of("wallet_app", "wallet_owner")) {
            assertThatThrownBy(() -> executeWithoutAdmission("wallet", role, wallet))
                    .as(role)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("RECOVERY_NOT_ADMITTED");
        }
        assertThatThrownBy(() -> executeWithoutAdmission(
                        "transactions",
                        "transactions_app",
                        "UPDATE reservation SET version = version + 1 WHERE reservation_id = gen_random_uuid()"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("RECOVERY_NOT_ADMITTED");
        // Admission in another epoch than the gate's, and a mode that the table does not allow.
        assertThatThrownBy(() -> {
                    try (Connection connection = Kernel.connect("wallet", "wallet_app")) {
                        connection.setAutoCommit(false);
                        try (Statement statement = connection.createStatement()) {
                            statement.execute("SELECT set_config('ebenyra.admission', '999999:REGULAR', true)");
                            statement.execute(wallet);
                        }
                    }
                })
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("admitted in epoch 999999");
        assertThatThrownBy(() -> {
                    try (Connection connection = Kernel.connect("ledger", "ledger_app")) {
                        connection.setAutoCommit(false);
                        Kernel.admit(connection, "RECORD");
                        try (Statement statement = connection.createStatement()) {
                            statement.execute(journal(UUID.randomUUID()));
                        }
                    }
                })
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("mode RECORD may not change journal");
    }

    @Test
    void financialHistoryIsAppendOnlyForRuntimeAndOwnerRoles() {
        for (String sql : List.of(
                "UPDATE journal_line SET amount_minor = amount_minor + 1",
                "DELETE FROM journal_line",
                "UPDATE journal SET currency = 'XTS'",
                "DELETE FROM journal")) {
            assertRejected("ledger", "ledger_app", "permission denied", sql);
            assertRejected("ledger", "ledger_owner", "append-only", sql);
        }
        assertRejected("wallet", "wallet_app", "permission denied", "DELETE FROM wallet_movement");
        assertRejected("wallet", "wallet_owner", "append-only", "UPDATE wallet_movement SET amount_minor = 1");
        assertRejected("transactions", "transactions_app", "permission denied", "DELETE FROM money_operation");
        assertRejected("transactions", "transactions_owner", "append-only", "DELETE FROM step_receipt");
    }

    private static String journal(UUID id) {
        return "INSERT INTO journal (id, tenant_id, book_id, posting_key, payload_hash, operation_id,"
                + " currency, intent_hash) VALUES ('" + id + "', gen_random_uuid(), gen_random_uuid(), '" + id
                + "', repeat('0', 64), gen_random_uuid(), 'XTS', repeat('0', 64))";
    }

    private static String line(UUID journal, int number, String side, long amount) {
        return "INSERT INTO journal_line VALUES ('" + journal + "', " + number + ", 'SYNTHETIC_FUNDING_CLEARING', '', '"
                + side + "', " + amount + ")";
    }

    @Test
    void unbalancedOrIncompleteJournalsCannotCommit() {
        UUID unbalanced = UUID.randomUUID();
        assertRejected(
                "ledger",
                "ledger_app",
                "is not balanced",
                journal(unbalanced),
                line(unbalanced, 1, "D", 100),
                line(unbalanced, 2, "C", 99));
        UUID empty = UUID.randomUUID();
        assertRejected("ledger", "ledger_app", "is not balanced", journal(empty));
        assertThat(kernel.count("ledger", "SELECT count(*) FROM journal WHERE id IN (?, ?)", unbalanced, empty))
                .isZero();
    }

    @Test
    void aCommittedJournalAcceptsNoFurtherLines() throws SQLException {
        UUID id = UUID.randomUUID();
        execute("ledger", "ledger_app", journal(id), line(id, 1, "D", 5), line(id, 2, "C", 5));

        // Even a balanced pair would rewrite history.
        assertRejected("ledger", "ledger_app", "is closed", line(id, 3, "D", 1), line(id, 4, "C", 1));
    }

    @Test
    void forcingTheCommitCheckEarlyDoesNotAdmitAnUnbalancedLine() {
        UUID id = UUID.randomUUID();
        assertRejected(
                "ledger",
                "ledger_app",
                "is not balanced",
                journal(id),
                line(id, 1, "D", 5),
                line(id, 2, "C", 5),
                "SET CONSTRAINTS ALL IMMEDIATE",
                line(id, 3, "D", 1000000));
        assertThat(kernel.count("ledger", "SELECT count(*) FROM journal WHERE id = ?", id))
                .isZero();
    }

    @Test
    void aSuppliedCreationTransactionIdIsIgnored() throws SQLException {
        UUID id = UUID.randomUUID();
        String forged = "INSERT INTO journal (id, tenant_id, book_id, posting_key, payload_hash, operation_id,"
                + " currency, created_xact, intent_hash) VALUES ('" + id
                + "', gen_random_uuid(), gen_random_uuid(), '" + id
                + "', repeat('0', 64), gen_random_uuid(), 'XTS', '999999999999', repeat('0', 64))";
        execute("ledger", "ledger_app", forged, line(id, 1, "D", 5), line(id, 2, "C", 5));

        assertThat(kernel.count(
                        "ledger", "SELECT count(*) FROM journal WHERE id = ? AND created_xact = '999999999999'", id))
                .isZero();
    }

    @Test
    void theRuntimeRoleCannotEditABalanceOrRewriteAReceipt() {
        assertRejected(
                "wallet",
                "wallet_app",
                "not explained by its movements",
                "UPDATE wallet_account SET available_minor = available_minor + 1000 WHERE id = '" + wallet + "'");
        assertRejected(
                "wallet",
                "wallet_app",
                "identity is immutable",
                "UPDATE wallet_account SET player_ref = gen_random_uuid() WHERE id = '" + wallet + "'");
        assertRejected(
                "wallet",
                "wallet_app",
                "opens empty",
                "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency, available_minor)"
                        + " VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                        + " 'XTS', 100)");
        assertRejected("wallet", "wallet_app", "receipt is immutable", "UPDATE command_receipt SET response = '{}'");
    }

    @Test
    void theRuntimeRoleCannotRewriteSagaOrReservationHistory() throws SQLException {
        assertRejected(
                "transactions",
                "transactions_app",
                "terms are immutable",
                "UPDATE reservation SET amount_minor = amount_minor + 1");
        assertRejected(
                "transactions",
                "transactions_app",
                "cannot move from",
                "UPDATE reservation SET state = 'RESERVED' WHERE wallet_id = '" + wallet + "'");
        UUID id = UUID.randomUUID();
        String pendingDeposit = deposit(id, "WALLET_VERIFY", "PENDING");
        String where = " WHERE id = '" + id + "'";
        // Rolled back by the failing statement, so no stray pending row survives.
        assertRejected(
                "transactions",
                "transactions_app",
                "cannot move from",
                pendingDeposit,
                "UPDATE money_operation SET step = 'WALLET_CREDIT'" + where);
        assertRejected(
                "transactions",
                "transactions_app",
                "cannot be rejected after an effect",
                pendingDeposit,
                "UPDATE money_operation SET step = 'LEDGER_POST'" + where,
                "UPDATE money_operation SET status = 'REJECTED'" + where);
        assertRejected(
                "transactions",
                "transactions_app",
                "is blocked",
                pendingDeposit,
                "UPDATE money_operation SET recovery_blocked = true" + where,
                "UPDATE money_operation SET recovery_blocked = false" + where);
    }

    private static String deposit(UUID id, String step, String status) {
        return "INSERT INTO money_operation (id, tenant_id, book_id, caller, type, idempotency_key,"
                + " payload_hash, wallet_id, currency, amount_minor, step, status, next_attempt_at,"
                + " lease_expires_at, identity_version) VALUES ('" + id + "', gen_random_uuid(), gen_random_uuid(),"
                + " 'x', 'DEPOSIT', '" + id + "', repeat('0', 64), gen_random_uuid(), 'XTS', 1, '" + step + "', '"
                + status + "', now() + interval '1 day', now() + interval '1 day', 1)";
    }

    @Test
    void sagasAndReservationsCannotBeCreatedPartWayThrough() {
        for (String statement : List.of(
                deposit(UUID.randomUUID(), "WALLET_CREDIT", "PENDING"),
                deposit(UUID.randomUUID(), "WALLET_VERIFY", "REJECTED"))) {
            assertRejected("transactions", "transactions_app", "must start at the beginning", statement);
        }
        assertRejected(
                "transactions",
                "transactions_app",
                "must start pending",
                "INSERT INTO reservation (reservation_id, tenant_id, book_id, caller, wallet_id, product, currency,"
                        + " amount_minor, state) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                        + " 'x', gen_random_uuid(), 'CASINO', 'XTS', 1, 'RESERVED')");
    }

    /** A reservation that waits for a decision, and that decision refused, all in one transaction. */
    private static List<String> refusedDecision(UUID reservation, String waiting, String type, UUID operation) {
        return List.of(
                "INSERT INTO reservation (reservation_id, tenant_id, book_id, caller, wallet_id, product, currency,"
                        + " amount_minor, state) VALUES ('" + reservation + "', gen_random_uuid(), gen_random_uuid(),"
                        + " 'x', gen_random_uuid(), 'CASINO', 'XTS', 1, 'RESERVE_PENDING')",
                "UPDATE reservation SET state = 'RESERVED' WHERE reservation_id = '" + reservation + "'",
                "UPDATE reservation SET state = '" + waiting + "' WHERE reservation_id = '" + reservation + "'",
                "INSERT INTO money_operation (id, tenant_id, book_id, caller, type, idempotency_key, payload_hash,"
                        + " wallet_id, reservation_id, currency, amount_minor, step, status, next_attempt_at,"
                        + " lease_expires_at, identity_version) SELECT '" + operation + "', tenant_id, book_id, 'x', '"
                        + type + "', '" + operation + "', repeat('0', 64), wallet_id, reservation_id, 'XTS', 1,"
                        + " 'WALLET_BIND', 'PENDING', now() + interval '1 day', now() + interval '1 day', 1 FROM"
                        + " reservation"
                        + " WHERE reservation_id = '" + reservation + "'",
                "UPDATE money_operation SET status = 'REJECTED' WHERE id = '" + operation + "'",
                "UPDATE reservation SET state = 'RESERVED' WHERE reservation_id = '" + reservation + "'");
    }

    @Test
    void aReservationReturnsToReservedOnlyWithTheRejectionOfItsOwnKindOfDecision() throws SQLException {
        String mismatch = "returns to reserved only with a rejected decision of its own kind";
        // A finalization is returned by a rejected finalization and a release by a rejected cancellation.
        assertRejected(
                "transactions",
                "transactions_app",
                mismatch,
                refusedDecision(UUID.randomUUID(), "RELEASE_PENDING", "FINALIZE_LOSS", UUID.randomUUID())
                        .toArray(String[]::new));
        assertRejected(
                "transactions",
                "transactions_app",
                mismatch,
                refusedDecision(UUID.randomUUID(), "FINALIZE_PENDING", "CANCEL", UUID.randomUUID())
                        .toArray(String[]::new));
        execute(
                "transactions",
                "transactions_app",
                refusedDecision(UUID.randomUUID(), "RELEASE_PENDING", "CANCEL", UUID.randomUUID())
                        .toArray(String[]::new));
        execute(
                "transactions",
                "transactions_app",
                refusedDecision(UUID.randomUUID(), "FINALIZE_PENDING", "FINALIZE_WIN", UUID.randomUUID())
                        .toArray(String[]::new));
    }

    private static String credit(UUID wallet, long amount) {
        return "INSERT INTO wallet_movement (id, tenant_id, book_id, wallet_id, kind, amount_minor, operation_id,"
                + " journal_id, available_after, held_after) SELECT gen_random_uuid(), tenant_id, book_id, id,"
                + " 'CREDIT', " + amount + ", gen_random_uuid(), gen_random_uuid(), 0, 0 FROM wallet_account"
                + " WHERE id = '" + wallet + "'";
    }

    @Test
    void oneMovementCannotExplainTwoBalanceChangesEvenAcrossSavepoints() {
        String add = "UPDATE wallet_account SET available_minor = available_minor + 100 WHERE id = '" + wallet + "'";
        assertRejected("wallet", "wallet_app", "already changed in this transaction", credit(wallet, 100), add, add);
        assertRejected(
                "wallet",
                "wallet_app",
                "already changed in this transaction",
                credit(wallet, 100),
                add,
                "SAVEPOINT second",
                add);
    }

    @Test
    void forcingTheBalanceCheckEarlyDoesNotAdmitAnUnappliedMovement() {
        assertRejected(
                "wallet",
                "wallet_app",
                "not explained by its movements",
                "SET CONSTRAINTS ALL IMMEDIATE",
                "UPDATE wallet_account SET version = version + 1 WHERE id = '" + wallet + "'",
                credit(wallet, 100));
        kernel.assertReconciled(wallet);
    }

    @Test
    void movementsAndHoldsCannotExistWithoutTheirBalanceChange() {
        assertRejected("wallet", "wallet_app", "no matching wallet change", credit(wallet, 100));
        String fakeHold = "INSERT INTO fund_hold (hold_id, tenant_id, book_id, wallet_id, amount_minor, state,"
                + " opened_operation_id) SELECT gen_random_uuid(), tenant_id, book_id, id, 100, 'ACTIVE',"
                + " gen_random_uuid() FROM wallet_account WHERE id = '" + wallet + "'";
        assertRejected("wallet", "wallet_app", "no matching wallet change", fakeHold);
        // Pairing the fake hold with a balance change that moves nothing is refused too.
        assertRejected(
                "wallet",
                "wallet_app",
                "differs from its active holds",
                fakeHold,
                "UPDATE wallet_account SET version = version + 1 WHERE id = '" + wallet + "'");
        kernel.assertReconciled(wallet);
    }

    @Test
    void balancesCannotGoNegativeAndTerminalStatesAreFinal() {
        assertRejected(
                "wallet",
                "wallet_app",
                "wallet_account_available_minor_check",
                "UPDATE wallet_account SET available_minor = -1 WHERE id = '" + wallet + "'");
        assertRejected(
                "wallet",
                "wallet_app",
                "already terminal",
                "UPDATE fund_hold SET state = 'RELEASED' WHERE wallet_id = '" + wallet + "'");
        assertRejected(
                "transactions",
                "transactions_app",
                "is final",
                "UPDATE money_operation SET status = 'PENDING', step = 'LEDGER_POST' WHERE wallet_id = '" + wallet
                        + "'");
    }

    @Test
    void everyStateChangeLeftAnOutboxFactInTheSameDatabase() {
        long operations =
                kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE tenant_id = ?", kernel.tenant);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM outbox_event WHERE tenant_id = ?", kernel.tenant))
                .isEqualTo(operations);
        assertThat(kernel.count("ledger", "SELECT count(*) FROM outbox_event WHERE tenant_id = ?", kernel.tenant))
                .isEqualTo(kernel.count("ledger", "SELECT count(*) FROM journal WHERE tenant_id = ?", kernel.tenant));
        assertThat(kernel.count("wallet", "SELECT count(*) FROM outbox_event WHERE tenant_id = ?", kernel.tenant))
                .isPositive();
    }

    // ---- Review of the fence: truncation, temporary tables and the transaction timeout ----

    private static final List<String> FINANCIAL_SERVICES =
            List.of("wallet", "ledger", "transactions", "reconciliation");

    @Test
    void noTableOfAFinancialServiceCanBeTruncatedByItsOwner() throws SQLException {
        for (String service : FINANCIAL_SERVICES) {
            List<String> tables = Databases.rows(
                    service,
                    "SELECT tablename FROM pg_tables WHERE schemaname = 'public'"
                            + " AND tablename <> 'flyway_schema_history' ORDER BY tablename");
            assertThat(tables).as("tables of %s", service).contains("outbox_event", "recovery_gate");
            for (String table : tables) {
                try (Connection connection = Kernel.connect(service, service + "_owner");
                        Statement statement = connection.createStatement()) {
                    assertThatThrownBy(() -> statement.execute("TRUNCATE " + table + " CASCADE"))
                            .as("%s.%s", service, table)
                            .isInstanceOf(SQLException.class)
                            .hasMessageContaining("append-only");
                }
            }
        }
    }

    @Test
    void everyFunctionOfTheGateResolvesNamesInItsOwnSchemaBeforeAnyTemporaryOne() {
        for (String service : FINANCIAL_SERVICES) {
            List<String> functions = Databases.rows(
                    service,
                    "SELECT proname || '|' || coalesce(array_to_string(proconfig, ','), '') FROM pg_proc"
                            + " WHERE pronamespace = 'public'::regnamespace AND proname LIKE 'recovery\\_%'");
            assertThat(functions).as("functions of %s", service).hasSizeGreaterThanOrEqualTo(5);
            assertThat(functions)
                    .as("functions of %s", service)
                    .allSatisfy(function -> assertThat(function).endsWith("|search_path=public, pg_temp"));
        }
    }

    @Test
    void aTemporaryTableNamedLikeTheGateCannotFakeAnOpenGate() throws SQLException {
        long epoch = Long.parseLong(Databases.value("wallet", "SELECT epoch FROM recovery_gate"));
        assertThat(Databases.value("wallet", "SELECT phase FROM recovery_gate")).isEqualTo("OPEN");
        // The owner can create a temporary table. A reassertion is not admitted by the real gate, which
        // is open and not reasserting, whatever a table of the same name in the session says.
        try (Connection owner = Kernel.connect("wallet", "wallet_owner");
                Statement statement = owner.createStatement()) {
            owner.setAutoCommit(false);
            statement.execute("CREATE TEMPORARY TABLE recovery_gate (LIKE public.recovery_gate)");
            statement.execute("INSERT INTO pg_temp.recovery_gate VALUES (true, " + epoch
                    + ", 'REASSERTING', NULL, '9:x', now())");
            statement.execute("SELECT set_config('ebenyra.admission', '" + epoch + ":REASSERT:REASSERTING', true)");
            assertThatThrownBy(() -> statement.execute(
                            "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency)"
                                    + " VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                    + " gen_random_uuid(), 'XTS')"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("RECOVERY_IN_PROGRESS");
        }
    }

    @Test
    void theRuntimeRolesCannotCreateTemporaryTables() {
        for (String service : FINANCIAL_SERVICES) {
            assertThatThrownBy(() -> {
                        try (Connection connection = Kernel.connect(service, service + "_app");
                                Statement statement = connection.createStatement()) {
                            statement.execute("CREATE TEMPORARY TABLE recovery_gate (x int)");
                        }
                    })
                    .as(service)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");
        }
    }

    /** The control plane waits for this long; the services must enforce no more than it. */
    @Test
    void theRuntimeRolesAndTheConfigurationOfEveryServiceEnforceTheTimeoutTheControlPlaneRelaysOn() throws Exception {
        Pattern option = Pattern.compile("transaction_timeout=(\\d+)");
        for (String service : FINANCIAL_SERVICES) {
            // The role carries it, so that a connection that states nothing is bounded too.
            try (Connection connection = Kernel.connect(service, service + "_app");
                    Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery("SHOW transaction_timeout")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).as("role of %s", service).isEqualTo("5s");
            }
            // The connections state it too.
            try (InputStream resource = Kernel.class.getResourceAsStream("/" + service + ".yml")) {
                assertThat(resource).as("%s.yml", service).isNotNull();
                Matcher matcher = option.matcher(new String(resource.readAllBytes(), StandardCharsets.UTF_8));
                assertThat(matcher.find())
                        .as("transaction_timeout in %s.yml", service)
                        .isTrue();
                assertThat(Duration.ofMillis(Long.parseLong(matcher.group(1))))
                        .as("configuration of %s", service)
                        .isEqualTo(FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT);
            }
        }
    }
}
