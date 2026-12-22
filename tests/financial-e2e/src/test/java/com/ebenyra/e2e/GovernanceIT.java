package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.RECONCILIATION_FREEZE;
import static com.ebenyra.e2e.Kernel.RECOVERY_CHECKER;
import static com.ebenyra.e2e.Kernel.RECOVERY_MAKER;
import static com.ebenyra.e2e.Kernel.RELEASE_CHECKER;
import static com.ebenyra.e2e.Kernel.RELEASE_MAKER;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Lasting guard verdicts, governed freeze release, governed resume and reservation expiry. */
class GovernanceIT {

    private static Kernel kernel;

    @BeforeAll
    static void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterAll
    static void stopServices() {
        kernel.close();
    }

    @AfterEach
    void healLinks() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
    }

    private static void assertCode(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).isEqualTo(code);
    }

    private static void execute(String database, String... statements) throws SQLException {
        try (Connection connection = Kernel.connect(database, database + "_app")) {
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

    private static void assertRejected(String database, String message, String... statements) {
        assertThatThrownBy(() -> execute(database, statements))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    private static long operationsOf(UUID wallet) {
        return kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet);
    }

    // ---- One verdict per idempotency key ----

    @Test
    void aFinalDenialStaysTheVerdictOfItsKeyAfterTheGuardChangesItsMind() {
        UUID wallet = kernel.fundedWallet("100.00");
        String reserveKey = key();
        long before = operationsOf(wallet);
        SyntheticGuard.EXCLUDED_WALLETS.add(wallet);
        assertCode(kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey), 403, "DENIED");
        SyntheticGuard.EXCLUDED_WALLETS.remove(wallet);

        assertCode(kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey), 403, "DENIED");
        assertCode(kernel.reserve(CASINO, wallet, "CASINO", "11.00", reserveKey), 409, "IDEMPOTENCY_CONFLICT");

        assertThat(operationsOf(wallet)).isEqualTo(before);
        succeeded(kernel.reserve(CASINO, wallet, "CASINO", "10.00", key()));
        assertRejected("transactions", "permission denied", "UPDATE intent_decision SET outcome = 'ACCEPTED'");
        assertRejected("transactions", "permission denied", "DELETE FROM intent_decision");
    }

    @Test
    void aRetryableGuardFailureIsNotAVerdict() {
        UUID wallet = kernel.fundedWallet("100.00");
        String reserveKey = key();
        SyntheticGuard.UNAVAILABLE_WALLETS.add(wallet);
        assertCode(kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey), 503, "GUARD_UNAVAILABLE");
        SyntheticGuard.UNAVAILABLE_WALLETS.remove(wallet);

        succeeded(kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey));
    }

    @Test
    void concurrentRetriesWithADisagreeingGuardShareOneVerdict() throws Exception {
        for (int round = 0; round < 5; round++) {
            UUID wallet = kernel.fundedWallet("100.00");
            long before = operationsOf(wallet);
            String reserveKey = key();
            SyntheticGuard.ALTERNATING_WALLETS.put(wallet, new AtomicInteger(round));

            List<Response> responses =
                    concurrently(8, () -> kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey));

            long created = operationsOf(wallet) - before;
            assertThat(created).isIn(0L, 1L);
            for (Response response : responses) {
                if (created == 0) {
                    assertCode(response, 403, "DENIED");
                } else {
                    assertThat(response.status()).as(response.body().toString()).isIn(200, 202);
                }
            }
            assertThat(responses.stream()
                            .map(r -> r.text("operationId"))
                            .distinct()
                            .count())
                    .isOne();
        }
    }

    private static List<Response> concurrently(int count, java.util.concurrent.Callable<Response> call)
            throws InterruptedException, ExecutionException {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(executor.submit(call));
            }
            List<Response> results = new ArrayList<>();
            for (Future<Response> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    // ---- Governed freeze release ----

    private static Response walletPost(String token, UUID wallet, String action, Map<String, Object> body) {
        return kernel.post(Kernel.url(kernel.wallet), token, "/internal/v1/wallets/" + wallet + "/" + action, body);
    }

    private static void freeze(UUID wallet) {
        assertThat(walletPost(RECONCILIATION_FREEZE, wallet, "freeze", kernel.body("reason", "synthetic"))
                        .status())
                .isEqualTo(200);
    }

    private static UUID requestRelease(UUID wallet) {
        Response response =
                walletPost(RELEASE_MAKER, wallet, "unfreeze-requests", kernel.body("reason", "synthetic review"));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response.id("requestId");
    }

    private static Response approveRelease(String token, UUID wallet, UUID request) {
        return walletPost(token, wallet, "unfreeze-approvals", kernel.body("requestId", request));
    }

    @Test
    void aFreezeIsReleasedOnlyByASecondPrincipal() {
        UUID wallet = kernel.fundedWallet("100.00");
        assertCode(
                walletPost(RELEASE_MAKER, wallet, "unfreeze-requests", kernel.body("reason", "early")),
                409,
                "WALLET_NOT_FROZEN");
        freeze(wallet);
        UUID request = requestRelease(wallet);

        assertCode(
                walletPost(RELEASE_MAKER, wallet, "unfreeze-requests", kernel.body("reason", "again")),
                409,
                "RELEASE_ALREADY_REQUESTED");
        for (String token : List.of(RELEASE_MAKER, RECONCILIATION_FREEZE)) {
            assertCode(approveRelease(token, wallet, request), 403, "FORBIDDEN");
        }
        assertThat(kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()).text("reason"))
                .isEqualTo("WALLET_BLOCKED");

        assertThat(approveRelease(RELEASE_CHECKER, wallet, request).status()).isEqualTo(200);

        succeeded(kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()));
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("99.00", "1.00"));
        assertCode(approveRelease(RELEASE_CHECKER, wallet, request), 409, "WALLET_NOT_FROZEN");
    }

    @Test
    void aLaterFreezeVoidsAPendingRelease() {
        UUID wallet = kernel.fundedWallet("100.00");
        freeze(wallet);
        UUID stale = requestRelease(wallet);
        freeze(wallet);

        assertCode(approveRelease(RELEASE_CHECKER, wallet, stale), 409, "RELEASE_REQUEST_NOT_PENDING");

        assertThat(approveRelease(RELEASE_CHECKER, wallet, requestRelease(wallet))
                        .status())
                .isEqualTo(200);
    }

    @Test
    void theDatabaseRefusesAnUnapprovedOrSelfApprovedRelease() throws SQLException {
        UUID wallet = kernel.fundedWallet("100.00");
        freeze(wallet);
        UUID request = requestRelease(wallet);
        String unfreeze = "UPDATE wallet_account SET status = 'ACTIVE', frozen_reason = NULL, version = version + 1"
                + " WHERE id = '" + wallet + "'";
        String approve = "UPDATE unfreeze_request SET approved_at = now(), approved_by = '";
        String thisRequest = "' WHERE id = '" + request + "'";

        assertRejected("wallet", "without an approved release", unfreeze);
        assertRejected(
                "wallet",
                "keeps its first freeze reason",
                "UPDATE wallet_account SET frozen_reason = 'other' WHERE id = '" + wallet + "'");
        assertRejected("wallet", "violates check constraint", approve + "release-maker" + thisRequest);
        assertRejected("wallet", "permission denied", "DELETE FROM unfreeze_request");
        // An approval counts only in the transaction that releases.
        execute("wallet", approve + "someone-else" + thisRequest);
        assertRejected("wallet", "without an approved release", unfreeze);
        assertRejected("wallet", "only be approved once", approve + "another" + thisRequest);
    }

    /** A dangerous grant introduced by configuration alone stops the service. */
    @Test
    void theWalletRefusesToStartWithADangerousGrant() {
        for (String permissions :
                List.of("wallet:unfreeze:request,wallet:unfreeze:approve", "wallet:freeze,wallet:unfreeze:approve")) {
            assertThatThrownBy(() -> Kernel.startWalletWithCaller("dangerous", permissions, false)
                            .close())
                    .rootCause()
                    .hasMessageContaining("must not hold both");
        }
        assertThatThrownBy(() -> Kernel.startWalletWithCaller("unscoped", "wallet:freeze", true)
                        .close())
                .rootCause()
                .hasMessageContaining("must list explicit scopes");
    }

    private static long count(String sql, Object... parameters) {
        return kernel.count("transactions", sql, parameters);
    }

    /** No protective service exists, so the shipped artifact accepts nothing new. */
    @Test
    void theShippedGuardRefusesNewIntentsButExistingObligationsSettle() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID won = kernel.reserved(wallet, "10.00");
        UUID cancelled = kernel.reserved(wallet, "5.00");
        kernel.transactions.close();
        kernel.startTransactionsAsShipped();
        try {
            String depositKey = key();
            for (Response refused : List.of(
                    kernel.deposit(wallet, "1.00", depositKey),
                    kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()))) {
                assertCode(refused, 503, "GUARD_UNAVAILABLE");
                assertThat(refused.body().get("retryable").asBoolean()).isTrue();
            }
            assertThat(count("SELECT count(*) FROM intent_decision WHERE idempotency_key = ?", depositKey))
                    .isZero();
            assertThat(operationsOf(wallet)).isEqualTo(3);
            succeeded(kernel.win(CASINO, won, "30.00", key()));
            succeeded(kernel.cancel(CASINO, cancelled, key()));
            assertThat(kernel.balance(wallet)).isEqualTo(new Balance("120.00", "0.00"));
            kernel.assertReconciled(wallet);
        } finally {
            restartTransactions();
        }
    }

    @Test
    void anExpiryIsTheOwnersCancellationUnderAReservedKey() {
        restartTransactions("--ebenyra.reservations.expiry.CASINO=1s");
        try {
            UUID wallet = kernel.fundedWallet("100.00");
            UUID reservation = kernel.reserved(wallet, "10.00");

            Kernel.await(() -> reservationState(reservation), "VOIDED"::equals);

            String hash = RequestHash.of("CANCEL", reservation, "XTS", 0L, 0L, 0L);
            assertThat(count(
                            "SELECT count(*) FROM money_operation WHERE reservation_id = ? AND type = 'CANCEL'"
                                    + " AND idempotency_key = ? AND caller = 'casino-adapter'"
                                    + " AND audit_reason = 'Reservation expired' AND payload_hash = ?",
                            reservation,
                            "reservation-expiry:" + reservation,
                            hash))
                    .isOne();
            Kernel.await(
                    () -> kernel.transactions
                            .getBean(MeterRegistry.class)
                            .find("ebenyra.reservations.expired")
                            .tag("product", "CASINO")
                            .counter(),
                    counter -> counter != null && counter.count() >= 1);
        } finally {
            restartTransactions();
        }
    }

    @Test
    void transactionsRefusesUnsafeStartupConfiguration() {
        kernel.transactions.close();
        try {
            refusesToStart("at least twice the downstream read timeout", "--ebenyra.recovery.lease=3s");
            refusesToStart(
                    "cannot be enabled for CASHIER_WITHDRAWAL", "--ebenyra.reservations.expiry.CASHIER_WITHDRAWAL=1s");
            refusesToStart("time-to-live must be positive", "--ebenyra.reservations.expiry.CASINO=0s");
            refusesToStart(
                    "must not hold both",
                    "--ebenyra.auth.callers.recovery-maker.permissions=money:recovery:request,money:recovery:approve");
            refusesToStart(
                    "must list explicit scopes",
                    "--ebenyra.auth.callers.unscoped.token-sha256=" + Kernel.sha("synthetic-unscoped-token"),
                    "--ebenyra.auth.callers.unscoped.permissions=money:recovery:read",
                    "--ebenyra.auth.callers.unscoped.all-scopes=true");
            // The credentials that quarantine and lift are as sensitive as the ones that approve: never every scope.
            for (String permission : new String[] {"money:restore:lift", "money:restore:quarantine"}) {
                refusesToStart(
                        "must list explicit scopes",
                        "--ebenyra.auth.callers.unscoped.token-sha256=" + Kernel.sha("synthetic-unscoped-token"),
                        "--ebenyra.auth.callers.unscoped.permissions=" + permission,
                        "--ebenyra.auth.callers.unscoped.all-scopes=true");
            }
        } finally {
            kernel.startTransactions();
        }
    }

    private static void refusesToStart(String message, String... overrides) {
        assertThatThrownBy(() -> kernel.startTransactions(overrides))
                .rootCause()
                .hasMessageContaining(message);
    }

    // ---- Governed resume of a blocked operation ----

    private static Response recovery(String token, UUID operation, String action, Map<String, Object> body) {
        return kernel.post(
                Kernel.url(kernel.transactions),
                token,
                "/v1/money/recovery/operations/" + operation + "/" + action,
                body);
    }

    @Test
    void aBlockedOperationResumesOnlyThroughRequestAndApprovalAndAppliesOnce() throws SQLException {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        kernel.walletLink.inject(Mode.CONFLICT, "/capture");
        UUID operation =
                pending(kernel.win(CASINO, reservation, "250.00", key())).id("operationId");
        Kernel.await(
                () -> kernel.operation(CASINO, operation),
                r -> r.body().get("recoveryBlocked").asBoolean());
        kernel.walletLink.heal();
        assertRejected(
                "transactions",
                "has no approved resume",
                "UPDATE money_operation SET recovery_blocked = false, lease_epoch = lease_epoch + 1 WHERE id = '"
                        + operation + "'");

        Response listed = kernel.get(
                Kernel.url(kernel.transactions), RECOVERY_MAKER, "/v1/money/recovery/operations" + kernel.scopeQuery());
        assertThat(listed.status()).isEqualTo(200);
        assertThat(blockedIds(listed)).contains(operation.toString());
        assertThat(kernel.get(
                                Kernel.url(kernel.transactions),
                                CASINO,
                                "/v1/money/recovery/operations" + kernel.scopeQuery())
                        .status())
                .isEqualTo(403);
        Response requested = recovery(RECOVERY_MAKER, operation, "resume-requests", kernel.body("reason", "synthetic"));
        assertThat(requested.status()).as(requested.body().toString()).isEqualTo(200);
        UUID request = requested.id("requestId");
        assertCode(
                recovery(RECOVERY_MAKER, operation, "resume-requests", kernel.body("reason", "again")),
                409,
                "RESUME_ALREADY_REQUESTED");
        assertCode(
                recovery(RECOVERY_MAKER, operation, "resume-approvals", kernel.body("requestId", request)),
                403,
                "FORBIDDEN");

        long blockedEpoch = count("SELECT lease_epoch FROM money_operation WHERE id = ?", operation);
        assertThat(recovery(RECOVERY_CHECKER, operation, "resume-approvals", kernel.body("requestId", request))
                        .status())
                .isEqualTo(200);
        assertThat(count(
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?"
                                + " AND event_type = 'MoneyOperationRecoveryResumed'"
                                + " AND aggregate_type = 'MoneyOperation' AND aggregate_version = ?"
                                + " AND payload ->> 'requestId' = ?",
                        operation,
                        blockedEpoch + 1,
                        request.toString()))
                .isOne();

        kernel.awaitStatus(CASINO, operation, "SUCCEEDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("1150.00", "0.00"));
        assertThat(kernel.journalsFor(operation)).isOne();
        kernel.assertReconciled(wallet);
    }

    private static List<String> blockedIds(Response listed) {
        List<String> ids = new ArrayList<>();
        for (JsonNode node : listed.body().get("operations")) {
            if (node.get("recoveryBlocked").asBoolean()) {
                ids.add(node.get("operationId").asString());
            }
        }
        return ids;
    }

    // ---- Reservation expiry ----

    private static String reservationState(UUID reservation) {
        try (Connection connection = Kernel.connect("transactions", "transactions_owner");
                var statement = connection.prepareStatement("SELECT state FROM reservation WHERE reservation_id = ?")) {
            statement.setObject(1, reservation);
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void restartTransactions(String... overrides) {
        kernel.transactions.close();
        kernel.startTransactions(overrides);
    }

    @Test
    void withoutAConfiguredTimeToLiveNothingExpires() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "10.00");

        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM reservation WHERE reservation_id = ? AND expires_at IS NULL",
                        reservation))
                .isOne();
    }

    @Test
    void aConfiguredExpiryReleasesCasinoHoldsOnceAndNeverCashierWithdrawals() {
        restartTransactions("--ebenyra.reservations.expiry.CASINO=1s");
        try {
            UUID wallet = kernel.fundedWallet("100.00");
            UUID casino = kernel.reserved(wallet, "10.00");
            UUID withdrawal = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "20.00", key()))
                    .id("reservationId");

            Kernel.await(() -> reservationState(casino), "VOIDED"::equals);

            assertThat(reservationState(withdrawal)).isEqualTo("RESERVED");
            assertThat(kernel.balance(wallet)).isEqualTo(new Balance("80.00", "20.00"));
            assertCode(kernel.win(CASINO, casino, "30.00", key()), 409, "RESERVATION_STATE");
            assertCode(kernel.cancel(CASINO, casino, "reservation-expiry:" + casino), 400, "INVALID_IDEMPOTENCY_KEY");
            kernel.assertReconciled(wallet);
        } finally {
            restartTransactions();
        }
    }

    @Test
    void expiryAndAWinHaveExactlyOneOutcome() throws InterruptedException {
        restartTransactions("--ebenyra.reservations.expiry.CASINO=1s");
        try {
            UUID wallet = kernel.fundedWallet("1000.00");
            List<UUID> reservations = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                reservations.add(kernel.reserved(wallet, "10.00"));
            }
            // Spread the wins across the moment the time-to-live passes.
            Thread.sleep(700);
            int won = 0;
            for (UUID reservation : reservations) {
                Response win = kernel.win(CASINO, reservation, "25.00", key());
                assertThat(win.status()).as(win.body().toString()).isIn(200, 202, 409);
                Thread.sleep(80);
            }
            for (UUID reservation : reservations) {
                String state = Kernel.await(
                        () -> reservationState(reservation), s -> s.equals("VOIDED") || s.equals("SETTLED_WIN"));
                won += state.equals("SETTLED_WIN") ? 1 : 0;
                assertThat(kernel.count(
                                "transactions",
                                "SELECT count(*) FROM money_operation WHERE reservation_id = ?"
                                        + " AND type IN ('FINALIZE_WIN', 'CANCEL')",
                                reservation))
                        .isOne();
            }
            // Each win nets 15.00 on its 10.00 stake; an expiry returns the stake.
            int expected = 1000 + 15 * won;
            Kernel.await(() -> kernel.balance(wallet), new Balance(expected + ".00", "0.00")::equals);
            kernel.assertReconciled(wallet);
        } finally {
            restartTransactions();
        }
    }
}
