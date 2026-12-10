package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The Wallet's own protection (ADR-019): one intent per operation and one deciding operation per
 * hold. The callers here are what a Transactions database would be after it forgot what it did.
 */
class WalletRecoveryGuardIT {

    private static final String OTHER_INTENT = "6".repeat(64);

    private static Kernel kernel;

    @BeforeAll
    static void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterAll
    static void stopServices() {
        kernel.close();
    }

    private static Response post(UUID wallet, String path, Map<String, Object> body) {
        return kernel.post(
                Kernel.url(kernel.wallet), TRANSACTIONS, "/internal/v1/wallets/" + wallet + "/" + path, body);
    }

    private static Map<String, Object> command(String commandKey, UUID operation, String intent) {
        return kernel.body("commandKey", commandKey, "operationId", operation, "intentHash", intent);
    }

    private static UUID hold(UUID wallet, String amount) {
        UUID hold = UUID.randomUUID();
        Map<String, Object> body = command("hold-" + hold, UUID.randomUUID(), Kernel.SYNTHETIC_INTENT);
        body.put("holdId", hold);
        body.put("amount", amount);
        body.put("currency", "XTS");
        assertThat(post(wallet, "holds", body).text("status")).isEqualTo("APPLIED");
        return hold;
    }

    private static Response bind(UUID wallet, UUID hold, UUID operation) {
        return post(
                wallet,
                "holds/" + hold + "/binding",
                command(operation + ":WALLET_BIND", operation, Kernel.SYNTHETIC_INTENT));
    }

    private static Response release(UUID wallet, UUID hold, UUID operation) {
        return post(
                wallet,
                "holds/" + hold + "/release",
                command(operation + ":WALLET_RELEASE", operation, Kernel.SYNTHETIC_INTENT));
    }

    private static Response capture(UUID wallet, UUID hold, UUID operation, String amount) {
        Map<String, Object> body = command(operation + ":WALLET_CAPTURE", operation, Kernel.SYNTHETIC_INTENT);
        body.put("journalId", UUID.randomUUID());
        body.put("capture", amount);
        body.put("release", "0.00");
        body.put("credit", "0.00");
        body.put("currency", "XTS");
        return post(wallet, "holds/" + hold + "/capture", body);
    }

    private static long receipts(UUID operation) {
        return kernel.count(
                "wallet", "SELECT count(*) FROM command_receipt WHERE command_key LIKE ?", operation + ":%");
    }

    private static void assertCode(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).isEqualTo(code);
    }

    @Test
    void aBoundHoldIsEndedOnlyByTheOperationThatBoundIt() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID hold = hold(wallet, "40.00");
        UUID winner = UUID.randomUUID();
        assertThat(bind(wallet, hold, winner).text("status")).isEqualTo("APPLIED");
        assertThat(bind(wallet, hold, winner).text("status"))
                .as("a replay of the binding")
                .isEqualTo("APPLIED");
        UUID rival = UUID.randomUUID();

        assertCode(release(wallet, hold, rival), 409, "HOLD_DECIDED");
        assertCode(capture(wallet, hold, rival, "40.00"), 409, "HOLD_DECIDED");
        UUID refusedBinder = UUID.randomUUID();
        for (int replay = 0; replay < 2; replay++) {
            Response refused = bind(wallet, hold, refusedBinder);
            assertThat(refused.text("status")).isEqualTo("DENIED");
            assertThat(refused.text("reason")).isEqualTo("HOLD_DECIDED");
        }

        assertThat(receipts(refusedBinder)).isOne();
        assertThat(receipts(rival)).isZero();
        assertThat(kernel.movementsFor(rival)).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        assertThat(capture(wallet, hold, winner, "40.00").text("status")).isEqualTo("APPLIED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "0.00"));
    }

    @Test
    void anOperationCannotBeReusedForAnotherIntentEvenWithAKnownCommand() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID hold = hold(wallet, "10.00");
        UUID operation = UUID.randomUUID();
        assertThat(release(wallet, hold, operation).text("status")).isEqualTo("APPLIED");
        Map<String, Object> altered = command(operation + ":WALLET_RELEASE", operation, OTHER_INTENT);

        // The step hash is the same, so only the claim can tell that the intent changed.
        assertCode(post(wallet, "holds/" + hold + "/release", altered), 409, "OPERATION_CONFLICT");
        assertCode(
                post(wallet, "holds/" + hold + "/release", command("x", operation, "short")), 400, "INVALID_REQUEST");

        assertThat(receipts(operation)).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
    }

    private static <T> CompletableFuture<T> together(ExecutorService threads, CountDownLatch start, Supplier<T> call) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    return call.get();
                },
                threads);
    }

    @Test
    void concurrentConflictingDecisionsHaveExactlyOneWinner() {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 15; round++) {
                UUID wallet = kernel.fundedWallet("100.00");
                UUID hold = hold(wallet, "40.00");
                UUID binder = UUID.randomUUID();
                UUID releaser = UUID.randomUUID();
                CountDownLatch start = new CountDownLatch(1);
                CompletableFuture<Response> bound = together(threads, start, () -> bind(wallet, hold, binder));
                CompletableFuture<Response> released = together(threads, start, () -> release(wallet, hold, releaser));
                start.countDown();

                boolean bindWon = "APPLIED".equals(bound.join().text("status"));
                boolean releaseWon = released.join().status() == 200;

                assertThat(bindWon).as("round %d: exactly one wins", round).isNotEqualTo(releaseWon);
                assertThat(kernel.balance(wallet))
                        .isEqualTo(bindWon ? new Balance("60.00", "40.00") : new Balance("100.00", "0.00"));
                assertThat(kernel.count(
                                "wallet",
                                "SELECT count(*) FROM hold_decision WHERE hold_id = ? AND operation_id = ?",
                                hold,
                                bindWon ? binder : releaser))
                        .isOne();
            }
        }
    }

    private static void asRuntimeRole(String... statements) throws SQLException {
        try (Connection connection = Kernel.connect("wallet", "wallet_app")) {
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

    private static void assertRefused(String message, String... statements) {
        assertThatThrownBy(() -> asRuntimeRole(statements))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    @Test
    void theDatabaseEnforcesTheClaimAndTheDecisionOnItsOwn() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID hold = hold(wallet, "10.00");
        String endHold = "UPDATE fund_hold SET state = 'RELEASED', captured_minor = 0, released_minor = amount_minor,"
                + " terminal_operation_id = gen_random_uuid() WHERE hold_id = '" + hold + "'";

        assertRefused("is not decided by the operation that ends it", endHold);
        assertRefused("permission denied", "UPDATE operation_claim SET intent_hash = repeat('0', 64)");
        assertRefused("permission denied", "DELETE FROM hold_decision");
        // A credit that the balance explains, but that no operation claimed.
        assertRefused(
                "has no operation claim",
                "UPDATE wallet_account SET available_minor = available_minor + 100, version = version + 1"
                        + " WHERE id = '" + wallet + "'",
                "INSERT INTO wallet_movement (id, tenant_id, book_id, wallet_id, kind, amount_minor, operation_id,"
                        + " journal_id, available_after, held_after) SELECT gen_random_uuid(), tenant_id, book_id, id,"
                        + " 'CREDIT', 100, gen_random_uuid(), gen_random_uuid(), available_minor, held_minor"
                        + " FROM wallet_account WHERE id = '" + wallet + "'");
        release(wallet, hold, UUID.randomUUID());
        assertRefused(
                "cannot be decided",
                "INSERT INTO hold_decision (hold_id, tenant_id, book_id, operation_id) SELECT hold_id, tenant_id,"
                        + " book_id, gen_random_uuid() FROM fund_hold WHERE hold_id = '" + hold + "'"
                        + " ON CONFLICT DO NOTHING");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
    }
}
