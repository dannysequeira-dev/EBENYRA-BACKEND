package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.RECOVERY_CHECKER;
import static com.ebenyra.e2e.Kernel.RECOVERY_MAKER;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The Wallet, Ledger and Transactions databases are dumped, dropped and restored while operations are
 * pending, blocked and uncertain, and the services then finish them.
 *
 * <p>The three dumps are taken while no service writes, so they describe one instant. This is not a
 * point-in-time recovery across databases, and it proves nothing about dumps taken at different
 * instants.
 */
class RestoreWithUnfinishedOperationsIT {

    private static final List<String> DATABASES = List.of("wallet", "ledger", "transactions");

    /** Runs a command on the database server, as an operator would. A non-zero exit fails it. */
    private static void onServer(String command) {
        sql("COPY (SELECT 1) TO PROGRAM '" + command + "'");
    }

    private static void sql(String statement) {
        try (Connection connection = Kernel.administrator();
                Statement query = connection.createStatement()) {
            query.execute(statement);
        } catch (SQLException e) {
            throw new IllegalStateException(statement, e);
        }
    }

    /** Row count and an order-independent content digest of every table, and every sequence. */
    private static List<String> fingerprint(String service) {
        List<String> result = new ArrayList<>();
        for (String table :
                Databases.rows(service, "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1")) {
            result.add(table + " "
                    + Databases.value(
                            service,
                            "SELECT count(*), coalesce(md5(string_agg(md5(t::text), '' ORDER BY md5(t::text))), '-')"
                                    + " FROM \"" + table + "\" t"));
        }
        result.addAll(Databases.rows(
                service, "SELECT sequencename, last_value FROM pg_sequences WHERE schemaname = 'public' ORDER BY 1"));
        return result;
    }

    private static void dump(String service) {
        onServer("pg_dump -U sandbox_admin --format=custom --file=/tmp/db_" + service + ".dump db_" + service);
    }

    private static void dropAndRestore(String service) {
        String database = "db_" + service;
        sql("DROP DATABASE " + database + " WITH (FORCE)");
        sql("CREATE DATABASE " + database + " OWNER " + service + "_owner");
        // Database privileges live outside a single-database dump and must be applied again.
        sql("REVOKE CONNECT, TEMPORARY ON DATABASE " + database + " FROM PUBLIC");
        sql("GRANT CONNECT ON DATABASE " + database + " TO " + service + "_app");
        onServer("pg_restore -U sandbox_admin --exit-on-error --dbname=" + database + " /tmp/" + database + ".dump");
        onServer("rm -f /tmp/" + database + ".dump");
    }

    private static String saga(UUID operation) {
        return Databases.value(
                "transactions",
                "SELECT status, step, recovery_blocked, lease_epoch FROM money_operation WHERE id = ?",
                operation);
    }

    private static Response recovery(
            Kernel kernel, String token, UUID operation, String action, Map<String, Object> body) {
        return kernel.post(
                Kernel.url(kernel.transactions),
                token,
                "/v1/money/recovery/operations/" + operation + "/" + action,
                body);
    }

    private static void resume(Kernel kernel, UUID operation, UUID request) {
        assertThat(recovery(kernel, RECOVERY_CHECKER, operation, "resume-approvals", kernel.body("requestId", request))
                        .status())
                .isEqualTo(200);
    }

    private static UUID requestResume(Kernel kernel, UUID operation) {
        return recovery(kernel, RECOVERY_MAKER, operation, "resume-requests", kernel.body("reason", "synthetic"))
                .id("requestId");
    }

    private static String reconcile(Kernel kernel) {
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run =
                    kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body());
            assertThat(run.body().get("discrepant").asInt())
                    .as(run.body().toString())
                    .isZero();
            assertThat(run.body().get("orphanAccounts").asInt()).isZero();
            return run.text("status");
        }
    }

    @Test
    void restoredServicesKeepEveryVerdictAndFinishUnfinishedWorkExactlyOnce() throws IOException {
        try (Kernel kernel = new Kernel()) {
            kernel.transactions.close();
            kernel.startTransactions("--ebenyra.recovery.enabled=false");

            // Settled work, a rejection and a stored denial.
            UUID settledWallet = kernel.fundedWallet("100.00");
            String settledKey = key();
            UUID settledReservation = kernel.reserved(settledWallet, "10.00");
            UUID settled = succeeded(kernel.win(CASINO, settledReservation, "25.00", settledKey))
                    .id("operationId");
            UUID emptyWallet = kernel.openWallet();
            Response rejected = kernel.reserve(CASINO, emptyWallet, "CASINO", "1.00", key());
            assertThat(rejected.text("status")).isEqualTo("REJECTED");
            UUID excluded = kernel.openWallet();
            SyntheticGuard.EXCLUDED_WALLETS.add(excluded);
            String deniedKey = key();
            assertThat(kernel.deposit(excluded, "1.00", deniedKey).status()).isEqualTo(403);

            // P1: accepted, nothing journaled.
            UUID depositWallet = kernel.fundedWallet("100.00");
            String depositKey = key();
            kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
            UUID deposit =
                    pending(kernel.deposit(depositWallet, "25.00", depositKey)).id("operationId");
            kernel.ledgerLink.heal();
            // P2: journaled, not applied to the Wallet.
            UUID winWallet = kernel.fundedWallet("100.00");
            UUID winReservation = kernel.reserved(winWallet, "10.00");
            kernel.walletLink.inject(Mode.NOT_DELIVERED, "/capture");
            UUID win =
                    pending(kernel.win(CASINO, winReservation, "30.00", key())).id("operationId");
            // P3: the Wallet holds the funds, Transactions does not know it.
            kernel.walletLink.inject(Mode.RESPONSE_LOST, "/holds");
            UUID holdWallet = kernel.fundedWallet("100.00");
            UUID hold = pending(kernel.reserve(CASINO, holdWallet, "CASINO", "40.00", key()))
                    .id("operationId");
            kernel.walletLink.heal();
            // B1 and B2: blocked, the second with a resume request that nobody has approved.
            UUID firstWallet = kernel.fundedWallet("100.00");
            UUID firstReservation = kernel.reserved(firstWallet, "10.00");
            UUID secondWallet = kernel.fundedWallet("100.00");
            UUID secondReservation = kernel.reserved(secondWallet, "10.00");
            kernel.walletLink.inject(Mode.CONFLICT, "/capture");
            UUID blocked = pending(kernel.win(CASINO, firstReservation, "30.00", key()))
                    .id("operationId");
            UUID requested = pending(kernel.win(CASINO, secondReservation, "30.00", key()))
                    .id("operationId");
            kernel.walletLink.heal();
            UUID resumeRequest = requestResume(kernel, requested);
            kernel.transactions.close();

            List<String> blockedBefore = List.of(saga(blocked), saga(requested));
            List<List<String>> before = DATABASES.stream()
                    .map(RestoreWithUnfinishedOperationsIT::fingerprint)
                    .toList();
            assertThat(before).allSatisfy(tables -> assertThat(tables).isNotEmpty());
            DATABASES.forEach(RestoreWithUnfinishedOperationsIT::dump);
            DATABASES.forEach(RestoreWithUnfinishedOperationsIT::dropAndRestore);

            assertThat(DATABASES.stream()
                            .map(RestoreWithUnfinishedOperationsIT::fingerprint)
                            .toList())
                    .isEqualTo(before);
            for (String service : DATABASES) {
                for (String other : DATABASES) {
                    if (!service.equals(other)) {
                        assertThat(Databases.value(
                                        "wallet",
                                        "SELECT has_database_privilege(?, ?, 'CONNECT')",
                                        service + "_app",
                                        "db_" + other))
                                .isEqualTo("f");
                    }
                }
            }

            // Before recovery runs, unfinished work is neither drift nor success.
            kernel.startTransactions("--ebenyra.recovery.enabled=false");
            assertThat(reconcile(kernel)).isEqualTo("INCONCLUSIVE");
            kernel.transactions.close();
            kernel.startTransactions();

            kernel.awaitStatus(CASHIER, deposit, "SUCCEEDED");
            kernel.awaitStatus(CASINO, win, "SUCCEEDED");
            kernel.awaitStatus(CASINO, hold, "SUCCEEDED");
            assertThat(kernel.balance(depositWallet)).isEqualTo(new Balance("125.00", "0.00"));
            assertThat(kernel.balance(winWallet)).isEqualTo(new Balance("120.00", "0.00"));
            assertThat(kernel.balance(holdWallet)).isEqualTo(new Balance("60.00", "40.00"));
            for (UUID operation : List.of(deposit, win, hold)) {
                assertThat(kernel.journalsFor(operation)).isEqualTo(operation.equals(hold) ? 0 : 1);
                assertThat(Databases.rows(
                                "wallet",
                                "SELECT kind FROM wallet_movement WHERE operation_id = ? GROUP BY kind"
                                        + " HAVING count(*) > 1",
                                operation))
                        .isEmpty();
                assertThat(Databases.value(
                                "transactions", "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?", operation))
                        .isEqualTo("1");
            }
            // Recovery has run, and it left the blocked work exactly as it was.
            assertThat(List.of(saga(blocked), saga(requested))).isEqualTo(blockedBefore);

            // Keys and verdicts survived the restore.
            assertThat(succeeded(kernel.deposit(depositWallet, "25.00", depositKey))
                            .id("operationId"))
                    .isEqualTo(deposit);
            assertThat(kernel.deposit(depositWallet, "26.00", depositKey).text("code"))
                    .isEqualTo("IDEMPOTENCY_CONFLICT");
            assertThat(succeeded(kernel.win(CASINO, settledReservation, "25.00", settledKey))
                            .id("operationId"))
                    .isEqualTo(settled);
            assertThat(kernel.deposit(excluded, "1.00", deniedKey).text("code")).isEqualTo("DENIED");
            assertThat(kernel.balance(depositWallet)).isEqualTo(new Balance("125.00", "0.00"));
            assertThat(kernel.balance(settledWallet)).isEqualTo(new Balance("115.00", "0.00"));

            // Only the governed resume moves blocked work, using the request that was restored too.
            resume(kernel, requested, resumeRequest);
            resume(kernel, blocked, requestResume(kernel, blocked));
            kernel.awaitStatus(CASINO, requested, "SUCCEEDED");
            kernel.awaitStatus(CASINO, blocked, "SUCCEEDED");
            List.of(settledWallet, depositWallet, winWallet, holdWallet, firstWallet, secondWallet)
                    .forEach(kernel::assertReconciled);
            assertThat(reconcile(kernel)).isEqualTo("PASSED");
        }
    }
}
