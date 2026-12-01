package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.REVERSER;
import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Behaviour, idempotency, concurrency and isolation of the synthetic financial kernel. */
class FinancialKernelIT {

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

    private static void assertBalance(UUID wallet, String available, String held) {
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance(available, held));
        kernel.assertReconciled(wallet);
    }

    /** Releases all calls at once, to widen the race window. */
    private static <T> List<T> race(List<Callable<T>> calls) throws InterruptedException, ExecutionException {
        CountDownLatch gate = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> call : calls) {
                futures.add(executor.submit(() -> {
                    gate.await();
                    return call.call();
                }));
            }
            gate.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    // ---- Golden flows (docs/delivery/casino-integration.md synthetic example) ----

    @Test
    void casinoWinCreditsGrossReturnExactlyOnce() {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        assertBalance(wallet, "900.00", "100.00");

        succeeded(kernel.win(CASINO, reservation, "250.00", key()));

        assertBalance(wallet, "1150.00", "0.00");
    }

    @Test
    void casinoFullLossAndVoid() {
        UUID wallet = kernel.fundedWallet("1000.00");
        succeeded(kernel.loss(CASINO, kernel.reserved(wallet, "100.00"), "100.00", key()));
        assertBalance(wallet, "900.00", "0.00");

        Response voided = succeeded(kernel.cancel(CASINO, kernel.reserved(wallet, "100.00"), key()));

        assertThat(voided.text("reservationState")).isEqualTo("VOIDED");
        assertThat(kernel.journalsFor(voided.id("operationId"))).isZero();
        assertBalance(wallet, "900.00", "0.00");
    }

    @Test
    void withdrawalHoldsThenPaysOrReleases() {
        UUID wallet = kernel.fundedWallet("500.00");
        UUID paid = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "200.00", key()))
                .id("reservationId");
        assertBalance(wallet, "300.00", "200.00");
        succeeded(kernel.payout(paid, key()));
        assertBalance(wallet, "300.00", "0.00");

        UUID failed = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "300.00", key()))
                .id("reservationId");
        succeeded(kernel.cancel(CASHIER, failed, key()));
        assertBalance(wallet, "300.00", "0.00");
    }

    // ---- Idempotency ----

    @Test
    void sameKeyIsOneEffectAndAlteredPayloadConflicts() {
        UUID wallet = kernel.openWallet();
        String key = key();
        UUID first = succeeded(kernel.deposit(wallet, "50.00", key)).id("operationId");

        // An equivalent notation of the same amount is the same command.
        assertThat(succeeded(kernel.deposit(wallet, "50", key)).id("operationId"))
                .isEqualTo(first);
        Response altered = kernel.deposit(wallet, "50.01", key);

        assertThat(altered.status()).isEqualTo(409);
        assertThat(altered.text("code")).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(kernel.journalsFor(first)).isOne();
        assertThat(kernel.movementsFor(first)).isOne();
        assertBalance(wallet, "50.00", "0.00");
    }

    @Test
    void concurrentDuplicatesProduceOneEffect() throws Exception {
        UUID wallet = kernel.fundedWallet("1000.00");
        String reserveKey = key();
        List<Callable<Response>> reserves = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            reserves.add(() -> kernel.reserve(CASINO, wallet, "CASINO", "100.00", reserveKey));
        }
        List<Response> responses = race(reserves);

        assertThat(responses).allSatisfy(r -> assertThat(r.status()).isIn(200, 202));
        assertThat(responses.stream().map(r -> r.id("operationId")).distinct()).hasSize(1);
        UUID reservation = responses.getFirst().id("reservationId");
        kernel.awaitStatus(CASINO, responses.getFirst().id("operationId"), "SUCCEEDED");
        assertBalance(wallet, "900.00", "100.00");

        String winKey = key();
        List<Callable<Response>> wins = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            wins.add(() -> kernel.win(CASINO, reservation, "250.00", winKey));
        }
        List<Response> settled = race(wins);

        assertThat(settled).allSatisfy(r -> assertThat(r.status()).isIn(200, 202));
        assertThat(settled.stream().map(r -> r.id("operationId")).distinct()).hasSize(1);
        UUID operation = settled.getFirst().id("operationId");
        kernel.awaitStatus(CASINO, operation, "SUCCEEDED");
        assertThat(kernel.journalsFor(operation)).isOne();
        assertBalance(wallet, "1150.00", "0.00");
    }

    // ---- Concurrency ----

    @Test
    void concurrentSpendingNeverOverspends() throws Exception {
        UUID wallet = kernel.fundedWallet("1000.00");
        List<Callable<Response>> calls = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            // Casino stakes and withdrawals compete for the same funds.
            boolean withdrawal = i % 2 == 0;
            calls.add(() -> kernel.reserve(
                    withdrawal ? CASHIER : CASINO,
                    wallet,
                    withdrawal ? "CASHIER_WITHDRAWAL" : "CASINO",
                    "100.00",
                    key()));
        }
        List<Response> responses = race(calls);
        responses.forEach(r -> Kernel.await(
                () -> kernel.operation(tokenOf(r), r.id("operationId")), o -> !"PENDING".equals(o.text("status"))));

        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM money_operation WHERE wallet_id = ? AND type = 'RESERVE'"
                                + " AND status = 'SUCCEEDED'",
                        wallet))
                .isEqualTo(10);
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM money_operation WHERE wallet_id = ? AND type = 'RESERVE'"
                                + " AND status = 'REJECTED' AND status_reason = 'INSUFFICIENT_FUNDS'",
                        wallet))
                .isEqualTo(20);
        assertBalance(wallet, "0.00", "1000.00");
    }

    /** Operations are only visible to their owner, so look them up with the right credential. */
    private static String tokenOf(Response response) {
        long casinoOwned = kernel.count(
                "transactions",
                "SELECT count(*) FROM money_operation WHERE id = ? AND caller = 'casino-adapter'",
                response.id("operationId"));
        return casinoOwned == 1 ? CASINO : CASHIER;
    }

    @Test
    void competingDecisionsHaveExactlyOneWinner() throws Exception {
        for (int round = 0; round < 8; round++) {
            UUID wallet = kernel.fundedWallet("1000.00");
            UUID reservation = kernel.reserved(wallet, "100.00");
            List<Response> responses = race(List.of(
                    () -> kernel.win(CASINO, reservation, "250.00", key()),
                    () -> kernel.loss(CASINO, reservation, "100.00", key()),
                    () -> kernel.cancel(CASINO, reservation, key())));

            List<Response> winners =
                    responses.stream().filter(r -> r.status() != 409).toList();
            assertThat(winners).hasSize(1);
            Response winner = winners.getFirst();
            kernel.awaitStatus(CASINO, winner.id("operationId"), "SUCCEEDED");
            String expected = switch (winner.text("type")) {
                case "FINALIZE_WIN" -> "1150.00";
                case "FINALIZE_LOSS" -> "900.00";
                default -> "1000.00";
            };
            assertBalance(wallet, expected, "0.00");
        }
    }

    // ---- Refusals ----

    @Test
    void insufficientFundsAndUnknownWalletAreRejectedWithoutEffect() {
        UUID wallet = kernel.fundedWallet("10.00");
        Response refused = kernel.reserve(CASINO, wallet, "CASINO", "10.01", key());
        assertThat(refused.text("status")).isEqualTo("REJECTED");
        assertThat(refused.text("reason")).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(refused.text("reservationState")).isEqualTo("RESERVE_REJECTED");
        assertThat(kernel.win(CASINO, refused.id("reservationId"), "1.00", key())
                        .status())
                .isEqualTo(409);

        Response nowhere = kernel.deposit(UUID.randomUUID(), "10.00", key());

        assertThat(nowhere.text("status")).isEqualTo("REJECTED");
        assertThat(nowhere.text("reason")).isEqualTo("WALLET_NOT_FOUND");
        assertThat(kernel.journalsFor(nowhere.id("operationId"))).isZero();
        assertBalance(wallet, "10.00", "0.00");
    }

    @Test
    void invalidAmountsAndAmbiguousPayloadsAreRefused() {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");

        assertCode(kernel.loss(CASINO, reservation, "40.00", key()), 400, "PARTIAL_LOSS_DISABLED");
        assertCode(kernel.loss(CASINO, reservation, "100.01", key()), 400, "PARTIAL_LOSS_DISABLED");
        assertCode(kernel.win(CASINO, reservation, "0.00", key()), 400, "INVALID_AMOUNT");
        assertCode(kernel.win(CASINO, reservation, "-1.00", key()), 400, "INVALID_AMOUNT");
        assertCode(kernel.win(CASINO, reservation, "10000.01", key()), 400, "AMOUNT_ABOVE_MAXIMUM");
        assertCode(kernel.win(CASINO, reservation, "250.001", key()), 400, "INVALID_SCALE");
        assertCode(kernel.win(CASINO, reservation, "2.5e2", key()), 400, "INVALID_AMOUNT");

        // A JSON number is a binary floating point hazard and is never coerced.
        Map<String, Object> numeric = kernel.body("idempotencyKey", key(), "grossReturn", 250.00, "currency", "XTS");
        assertCode(kernel.money(CASINO, "/reservations/" + reservation + "/win", numeric), 400, "INVALID_REQUEST");
        // A provider sending netProfit alongside grossReturn is ambiguous.
        Map<String, Object> mixed =
                kernel.body("idempotencyKey", key(), "grossReturn", "250.00", "netProfit", "150.00", "currency", "XTS");
        assertCode(kernel.money(CASINO, "/reservations/" + reservation + "/win", mixed), 400, "INVALID_REQUEST");
        Map<String, Object> currency = kernel.body("idempotencyKey", key(), "grossReturn", "250.00", "currency", "USD");
        assertCode(
                kernel.money(CASINO, "/reservations/" + reservation + "/win", currency), 400, "UNSUPPORTED_CURRENCY");

        assertBalance(wallet, "900.00", "100.00");
    }

    private static void assertCode(Response response, int status, String code) {
        assertThat(response.text("code")).as(response.body().toString()).isEqualTo(code);
        assertThat(response.status()).isEqualTo(status);
    }

    // ---- Authorization and isolation ----

    @Test
    void callersAreAuthenticatedAndConfinedToTheirPermissions() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "10.00");

        assertThat(kernel.deposit(wallet, "1.00", key()).status()).isEqualTo(200);
        assertCode(kernel.reserve(null, wallet, "CASINO", "1.00", key()), 401, "UNAUTHENTICATED");
        assertCode(kernel.reserve("guess", wallet, "CASINO", "1.00", key()), 401, "UNAUTHENTICATED");
        assertCode(kernel.reserve(CASHIER, wallet, "CASINO", "1.00", key()), 403, "FORBIDDEN");
        assertCode(kernel.reserve(CASINO, wallet, "CASHIER_WITHDRAWAL", "1.00", key()), 403, "FORBIDDEN");
        assertCode(
                kernel.money(
                        CASINO,
                        "/deposits",
                        kernel.body("idempotencyKey", key(), "walletId", wallet, "amount", "1.00", "currency", "XTS")),
                403,
                "FORBIDDEN");
        // Another integration cannot see or settle this reservation.
        assertCode(kernel.cancel(CASHIER, reservation, key()), 404, "NOT_FOUND");
        assertCode(kernel.win(REVERSER, reservation, "20.00", key()), 404, "NOT_FOUND");

        // The workload credential of one hop is useless on another.
        assertThat(kernel.get(Kernel.url(kernel.wallet), CASINO, "/internal/v1/wallets/" + wallet + kernel.scopeQuery())
                        .status())
                .isEqualTo(401);
        assertThat(kernel.money(TRANSACTIONS, "/reservations", kernel.body()).status())
                .isEqualTo(401);
        assertBalance(wallet, "91.00", "10.00");
    }

    @Test
    void recordsAreInvisibleOutsideTheirTenantAndBook() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "10.00");
        UUID operation = succeeded(kernel.deposit(wallet, "5.00", key())).id("operationId");

        // The credential is granted this second scope, so data isolation itself is under test.
        String other = "?tenantId=" + kernel.otherTenant + "&bookId=" + kernel.otherBook;
        assertThat(kernel.get(Kernel.url(kernel.wallet), TRANSACTIONS, "/internal/v1/wallets/" + wallet + other)
                        .status())
                .isEqualTo(404);
        assertThat(kernel.get(Kernel.url(kernel.transactions), CASHIER, "/v1/money/operations/" + operation + other)
                        .status())
                .isEqualTo(404);
        Map<String, Object> foreign = kernel.body("idempotencyKey", key());
        foreign.put("tenantId", kernel.otherTenant);
        foreign.put("bookId", kernel.otherBook);
        assertThat(kernel.money(CASINO, "/reservations/" + reservation + "/cancellation", foreign)
                        .status())
                .isEqualTo(404);
        // A deposit scoped to another book cannot reach the wallet or journal anything.
        Map<String, Object> deposit =
                kernel.body("idempotencyKey", key(), "walletId", wallet, "amount", "5.00", "currency", "XTS");
        deposit.put("tenantId", kernel.otherTenant);
        deposit.put("bookId", kernel.otherBook);
        Response rejected = kernel.money(CASHIER, "/deposits", deposit);
        assertThat(rejected.text("status")).isEqualTo("REJECTED");
        assertThat(kernel.journalsFor(rejected.id("operationId"))).isZero();
        assertBalance(wallet, "95.00", "10.00");
    }

    @Test
    void aCredentialCannotNameAnotherTenantsScopeAndActInIt() {
        UUID wallet = kernel.fundedWallet("100.00");
        long before = kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet);

        // The scope and wallet identifiers are all correct; only the credential is not bound to them.
        assertCode(kernel.reserve(Kernel.OTHER_TENANT_CASINO, wallet, "CASINO", "1.00", key()), 403, "FORBIDDEN");
        Map<String, Object> ungranted =
                kernel.body("idempotencyKey", key(), "walletId", wallet, "amount", "1.00", "currency", "XTS");
        ungranted.put("tenantId", UUID.randomUUID());
        assertCode(kernel.money(CASHIER, "/deposits", ungranted), 403, "FORBIDDEN");

        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet))
                .isEqualTo(before);
        assertBalance(wallet, "100.00", "0.00");
    }

    @Test
    void anAcceptedCommandReplaysEvenWhenItWouldNowBeRefused() {
        UUID wallet = kernel.fundedWallet("100.00");
        String reserveKey = key();
        UUID operation = succeeded(kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey))
                .id("operationId");
        SyntheticGuard.EXCLUDED_WALLETS.add(wallet);

        assertThat(succeeded(kernel.reserve(CASINO, wallet, "CASINO", "10.00", reserveKey))
                        .id("operationId"))
                .isEqualTo(operation);
    }

    @Test
    void protectionDenialBlocksNewIntentsButNotExistingObligations() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "10.00");
        SyntheticGuard.EXCLUDED_WALLETS.add(wallet);
        long before = kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet);

        assertCode(kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()), 403, "DENIED");
        assertCode(kernel.deposit(wallet, "1.00", key()), 403, "DENIED");
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE wallet_id = ?", wallet))
                .isEqualTo(before);

        succeeded(kernel.win(CASINO, reservation, "25.00", key()));
        assertBalance(wallet, "115.00", "0.00");
    }

    // ---- Reversal ----

    @Test
    void reversalRestoresBalancesOnceThroughALinkedJournal() {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                .id("reservationId");
        Response win = succeeded(kernel.win(REVERSER, reservation, "250.00", key()));
        String reversalKey = key();

        Response reversal = succeeded(kernel.reverse(REVERSER, win.id("operationId"), reversalKey));

        assertThat(reversal.text("reservationState")).isEqualTo("REVERSED");
        assertBalance(wallet, "1000.00", "0.00");
        assertThat(succeeded(kernel.reverse(REVERSER, win.id("operationId"), reversalKey))
                        .id("operationId"))
                .isEqualTo(reversal.id("operationId"));
        assertThat(kernel.reverse(REVERSER, win.id("operationId"), key()).status())
                .isEqualTo(409);
        assertThat(kernel.count("ledger", "SELECT count(*) FROM journal WHERE reversal_of = ?", win.id("journalId")))
                .isOne();
        assertBalance(wallet, "1000.00", "0.00");
    }

    @Test
    void reversingALossCreditsTheStakeBack() {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                .id("reservationId");
        UUID loss =
                succeeded(kernel.loss(REVERSER, reservation, "100.00", key())).id("operationId");

        succeeded(kernel.reverse(REVERSER, loss, key()));

        assertBalance(wallet, "1000.00", "0.00");
    }

    @Test
    void reversalOfSpentWinningsIsRefusedWithNoEffect() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                .id("reservationId");
        Response win = succeeded(kernel.win(REVERSER, reservation, "250.00", key()));
        UUID withdrawal = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "200.00", key()))
                .id("reservationId");
        succeeded(kernel.payout(withdrawal, key()));

        Response refused = kernel.reverse(REVERSER, win.id("operationId"), key());

        // ADR-007 is open: no debt, no negative balance, no journal.
        assertThat(refused.text("status")).isEqualTo("REJECTED");
        assertThat(refused.text("reason")).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(refused.text("reservationState")).isEqualTo("SETTLED_WIN");
        assertThat(kernel.journalsFor(refused.id("operationId"))).isZero();
        assertBalance(wallet, "50.00", "0.00");
    }

    @Test
    void reversalIsNotAvailableWithoutItsPermission() {
        UUID wallet = kernel.fundedWallet("100.00");
        Response win = succeeded(kernel.win(CASINO, kernel.reserved(wallet, "10.00"), "20.00", key()));

        assertCode(kernel.reverse(CASINO, win.id("operationId"), key()), 403, "FORBIDDEN");
        assertBalance(wallet, "110.00", "0.00");
    }

    // ---- Wallet owner API: its own idempotency and invariants ----

    @Test
    void walletRefusesAlteredReplayAndSecondTerminalCommand() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID hold = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        Map<String, Object> command = kernel.body(
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "commandKey",
                "direct-" + hold,
                "operationId",
                operation,
                "holdId",
                hold,
                "amount",
                "10.00",
                "currency",
                "XTS");
        var base = Kernel.url(kernel.wallet);
        String path = "/internal/v1/wallets/" + wallet + "/holds";

        Response first = kernel.post(base, TRANSACTIONS, path, command);
        Response replay = kernel.post(base, TRANSACTIONS, path, command);
        assertThat(replay.body()).isEqualTo(first.body());
        command.put("amount", "11.00");
        assertCode(kernel.post(base, TRANSACTIONS, path, command), 409, "IDEMPOTENCY_CONFLICT");

        Map<String, Object> release = kernel.body(
                "intentHash", Kernel.SYNTHETIC_INTENT, "commandKey", "release-" + hold, "operationId", operation);
        assertThat(kernel.post(base, TRANSACTIONS, path + "/" + hold + "/release", release)
                        .text("status"))
                .isEqualTo("APPLIED");
        release.put("commandKey", "release-again-" + hold);
        assertCode(kernel.post(base, TRANSACTIONS, path + "/" + hold + "/release", release), 409, "HOLD_TERMINAL");
        assertBalance(wallet, "100.00", "0.00");
    }

    @Test
    void ownersRefuseASecondEffectForOneOperationEvenUnderANewKey() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        var walletUrl = Kernel.url(kernel.wallet);
        String credits = "/internal/v1/wallets/" + wallet + "/credits";
        var ledgerUrl = Kernel.url(kernel.ledger);
        List<Map<String, String>> lines = List.of(
                Map.of("account", "SYNTHETIC_FUNDING_CLEARING", "accountRef", "", "side", "D", "amount", "5.00"),
                Map.of(
                        "account",
                        "PLAYER_CASH_LIABILITY",
                        "accountRef",
                        wallet.toString(),
                        "side",
                        "C",
                        "amount",
                        "5.00"));
        Response journal = kernel.post(
                ledgerUrl,
                TRANSACTIONS,
                "/internal/v1/journals",
                kernel.body(
                        "intentHash",
                        Kernel.SYNTHETIC_INTENT,
                        "postingKey",
                        "p1-" + operation,
                        "operationId",
                        operation,
                        "currency",
                        "XTS",
                        "lines",
                        lines));
        assertThat(journal.status()).isEqualTo(200);
        assertCode(
                kernel.post(
                        ledgerUrl,
                        TRANSACTIONS,
                        "/internal/v1/journals",
                        kernel.body(
                                "intentHash",
                                Kernel.SYNTHETIC_INTENT,
                                "postingKey",
                                "p2-" + operation,
                                "operationId",
                                operation,
                                "currency",
                                "XTS",
                                "lines",
                                lines)),
                409,
                "DUPLICATE_EFFECT");
        assertThat(kernel.journalsFor(operation)).isOne();

        Map<String, Object> credit = kernel.body(
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "commandKey",
                "c1-" + operation,
                "operationId",
                operation,
                "journalId",
                journal.id("journalId"),
                "amount",
                "5.00",
                "currency",
                "XTS");
        assertThat(kernel.post(walletUrl, TRANSACTIONS, credits, credit).status())
                .isEqualTo(200);
        credit.put("commandKey", "c2-" + operation);
        credit.put("journalId", UUID.randomUUID());
        assertCode(kernel.post(walletUrl, TRANSACTIONS, credits, credit), 409, "DUPLICATE_EFFECT");
        assertBalance(wallet, "105.00", "0.00");
    }

    // ---- Randomized model check ----

    @Test
    void randomOperationSequencesMatchAnExactModel() {
        java.util.Random random = new java.util.Random(20261128L);
        UUID wallet = kernel.openWallet();
        long available = 0;
        List<long[]> open = new ArrayList<>();
        List<UUID> reservations = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            int choice = random.nextInt(5);
            long amount = random.nextLong(1, 5_000);
            if (choice == 0) {
                succeeded(kernel.deposit(wallet, decimal(amount), key()));
                available += amount;
            } else if (choice == 1) {
                Response response = kernel.reserve(CASINO, wallet, "CASINO", decimal(amount), key());
                if (amount <= available) {
                    succeeded(response);
                    available -= amount;
                    open.add(new long[] {amount});
                    reservations.add(response.id("reservationId"));
                } else {
                    assertThat(response.text("reason")).isEqualTo("INSUFFICIENT_FUNDS");
                }
            } else if (!open.isEmpty()) {
                int index = random.nextInt(open.size());
                long stake = open.remove(index)[0];
                UUID reservation = reservations.remove(index);
                if (choice == 2) {
                    succeeded(kernel.win(CASINO, reservation, decimal(amount), key()));
                    available += amount;
                } else if (choice == 3) {
                    succeeded(kernel.loss(CASINO, reservation, decimal(stake), key()));
                } else {
                    succeeded(kernel.cancel(CASINO, reservation, key()));
                    available += stake;
                }
            }
            long held = open.stream().mapToLong(h -> h[0]).sum();
            assertThat(kernel.balance(wallet))
                    .as("step %s", i)
                    .isEqualTo(new Balance(decimal(available), decimal(held)));
        }
        kernel.assertReconciled(wallet);
    }

    private static String decimal(long minorUnits) {
        return java.math.BigDecimal.valueOf(minorUnits, 2).toPlainString();
    }
}
