package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.RECONCILIATION_FREEZE;
import static com.ebenyra.e2e.Kernel.RELEASE_CHECKER;
import static com.ebenyra.e2e.Kernel.RELEASE_MAKER;
import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Which wallet owns a hold, and what two operators can do to one freeze at the same time. */
class WalletOwnershipIT {

    private static Kernel kernel;

    @BeforeAll
    static void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterAll
    static void stopServices() {
        kernel.close();
    }

    private static Response wallet(String token, UUID wallet, String path, Map<String, Object> body) {
        return kernel.post(Kernel.url(kernel.wallet), token, "/internal/v1/wallets/" + wallet + "/" + path, body);
    }

    private static Map<String, Object> holdCommand(String commandKey, UUID holdId, String amount) {
        return kernel.body(
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "commandKey",
                commandKey,
                "operationId",
                UUID.randomUUID(),
                "holdId",
                holdId,
                "amount",
                amount,
                "currency",
                "XTS");
    }

    private static long version(UUID wallet) {
        return kernel.count("wallet", "SELECT version FROM wallet_account WHERE id = ?", wallet);
    }

    private static long receipts(String commandKey) {
        return kernel.count("wallet", "SELECT count(*) FROM command_receipt WHERE command_key = ?", commandKey);
    }

    private static void assertCode(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).isEqualTo(code);
    }

    @Test
    void anotherWalletCanNeitherCaptureNorReleaseAHold() {
        UUID owner = kernel.fundedWallet("100.00");
        UUID other = kernel.fundedWallet("100.00");
        UUID hold = UUID.randomUUID();
        assertThat(wallet(TRANSACTIONS, owner, "holds", holdCommand("own-" + hold, hold, "40.00"))
                        .text("status"))
                .isEqualTo("APPLIED");
        // The other wallet holds the same amount, so only ownership can tell the two apart.
        assertThat(wallet(TRANSACTIONS, other, "holds", holdCommand("own-" + owner, UUID.randomUUID(), "40.00"))
                        .text("status"))
                .isEqualTo("APPLIED");
        long ownerVersion = version(owner);
        long otherVersion = version(other);
        String captureKey = "steal-capture-" + hold;
        String releaseKey = "steal-release-" + hold;

        assertCode(
                wallet(
                        TRANSACTIONS,
                        other,
                        "holds/" + hold + "/capture",
                        kernel.body(
                                "intentHash",
                                Kernel.SYNTHETIC_INTENT,
                                "commandKey",
                                captureKey,
                                "operationId",
                                UUID.randomUUID(),
                                "journalId",
                                UUID.randomUUID(),
                                "capture",
                                "40.00",
                                "release",
                                "0.00",
                                "credit",
                                "0.00",
                                "currency",
                                "XTS")),
                404,
                "NOT_FOUND");
        assertCode(
                wallet(
                        TRANSACTIONS,
                        other,
                        "holds/" + hold + "/release",
                        kernel.body(
                                "intentHash",
                                Kernel.SYNTHETIC_INTENT,
                                "commandKey",
                                releaseKey,
                                "operationId",
                                UUID.randomUUID())),
                404,
                "NOT_FOUND");

        assertThat(kernel.balance(owner)).isEqualTo(new Balance("60.00", "40.00"));
        assertThat(kernel.balance(other)).isEqualTo(new Balance("60.00", "40.00"));
        assertThat(version(owner)).isEqualTo(ownerVersion);
        assertThat(version(other)).isEqualTo(otherVersion);
        assertThat(receipts(captureKey) + receipts(releaseKey)).isZero();
    }

    @Test
    void aTakenHoldIdentifierIsRefusedAndLeavesNoTrace() {
        UUID owner = kernel.fundedWallet("100.00");
        UUID other = kernel.fundedWallet("100.00");
        UUID hold = UUID.randomUUID();
        wallet(TRANSACTIONS, owner, "holds", holdCommand("first-" + hold, hold, "10.00"));

        for (UUID target : new UUID[] {owner, other}) {
            String commandKey = "again-" + target + "-" + hold;
            long before = version(target);

            assertCode(
                    wallet(TRANSACTIONS, target, "holds", holdCommand(commandKey, hold, "10.00")), 409, "HOLD_EXISTS");

            assertThat(version(target)).isEqualTo(before);
            assertThat(receipts(commandKey)).isZero();
        }
        assertThat(kernel.balance(owner)).isEqualTo(new Balance("90.00", "10.00"));
        assertThat(kernel.balance(other)).isEqualTo(new Balance("100.00", "0.00"));
    }

    private static <T> CompletableFuture<T> together(CountDownLatch start, Supplier<T> call) {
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
                Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Whatever the order, a freeze that arrives around an approval leaves the wallet frozen: either it
     * voids the pending request, or it freezes again after the release.
     */
    @Test
    void aFreezeRacingAnApprovalAlwaysLeavesTheWalletFrozen() {
        for (int round = 0; round < 12; round++) {
            UUID id = kernel.fundedWallet("10.00");
            wallet(RECONCILIATION_FREEZE, id, "freeze", kernel.body("reason", "first"));
            Response requested =
                    wallet(RELEASE_MAKER, id, "unfreeze-requests", kernel.body("reason", "synthetic review"));
            assertThat(requested.status()).as(requested.body().toString()).isEqualTo(200);
            UUID request = requested.id("requestId");
            CountDownLatch start = new CountDownLatch(1);

            CompletableFuture<Response> approval = together(
                    start, () -> wallet(RELEASE_CHECKER, id, "unfreeze-approvals", kernel.body("requestId", request)));
            CompletableFuture<Response> freeze =
                    together(start, () -> wallet(RECONCILIATION_FREEZE, id, "freeze", kernel.body("reason", "second")));
            start.countDown();

            assertThat(freeze.join().status()).isEqualTo(200);
            Response approved = approval.join();
            boolean released = approved.status() == 200;
            if (!released) {
                assertCode(approved, 409, "RELEASE_REQUEST_NOT_PENDING");
            }
            assertThat(kernel.count(
                            "wallet",
                            "SELECT count(*) FROM wallet_account WHERE id = ? AND status = 'FROZEN'"
                                    + " AND freeze_sequence = 2 AND frozen_reason = ?",
                            id,
                            released ? "second" : "first"))
                    .as("round %d, released %s", round, released)
                    .isOne();
            assertThat(kernel.count(
                            "wallet",
                            "SELECT count(*) FROM unfreeze_request WHERE id = ? AND approved_by IS NOT NULL",
                            request))
                    .isEqualTo(released ? 1 : 0);
            assertThat(kernel.balance(id)).isEqualTo(new Balance("10.00", "0.00"));
        }
    }
}
