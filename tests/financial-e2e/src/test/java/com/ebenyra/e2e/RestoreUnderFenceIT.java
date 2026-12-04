package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Restores that go through the whole fenced procedure (incident, restore, reassertion, reconciliation,
 * quarantine, reopening) and then meet competing, duplicate and concurrent commands. The restore tests
 * of the owners cover each single step; these cover the sequence under the fence.
 */
class RestoreUnderFenceIT {

    private Kernel kernel;
    private RestoreScenario scenario;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
        scenario = new RestoreScenario(kernel);
    }

    @AfterEach
    void stopServices() {
        scenario.reopen();
        kernel.close();
    }

    /** What a forgotten, journaled win leaves behind once it has been found and quarantined. */
    private record ForgottenWin(UUID wallet, UUID reservation, UUID operation, String key) {}

    /**
     * The win is journaled but not applied to the Wallet when Transactions is restored to a point before
     * it. The fence is raised first. The recorded steps are reasserted, the recovery run finds what
     * Transactions forgot, and it is quarantined with its original intent. The environment is reopened.
     */
    private ForgottenWin forgottenWinQuarantinedAndReopened() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/capture");
        String key = key();
        UUID win = pending(kernel.win(CASINO, reservation, "90.00", key)).id("operationId");
        assertThat(kernel.journalsFor(win)).isOne();
        String intent = Databases.value("ledger", "SELECT intent_hash FROM journal WHERE operation_id = ?", win);

        scenario.incident();
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.walletLink.heal();
        kernel.startTransactions();
        scenario.reasserting();
        Response reasserted = scenario.reassert();
        assertThat(reasserted.status()).as(reasserted.body().toString()).isEqualTo(200);
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);
            assertThat(RestoreScenario.status(run)).isEqualTo("DISCREPANCIES");
            assertThat(scenario.kinds(reconciliation, wallet)).contains("UNKNOWN_OPERATION");
            List<Map<String, Object>> findings = scenario.findings(reconciliation, wallet).stream()
                    .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                    .map(node -> Map.<String, Object>of(
                            "findingId", node.get("discrepancyId").asString(),
                            "category", "OPERATION",
                            "subject", win,
                            "expectedOperation", win,
                            "intentHash", intent))
                    .toList();
            Response quarantined = scenario.quarantine(findings);
            assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
            assertThat(quarantined.body().get("evidenceKept").asBoolean()).isTrue();
        }
        scenario.reopen();
        return new ForgottenWin(wallet, reservation, win, key);
    }

    @Test
    void aReleaseThatCompetesWithAForgottenWinIsRefusedAndTheWinCompletesOnce() {
        ForgottenWin forgotten = forgottenWinQuarantinedAndReopened();

        Response cancel = kernel.cancel(CASINO, forgotten.reservation(), key());

        // The Wallet bound the hold to the win before the Ledger was called, so the release is refused.
        assertThat(cancel.text("status")).as(cancel.body().toString()).isEqualTo("REJECTED");
        assertThat(cancel.text("reason")).isEqualTo("HOLD_DECIDED");
        assertThat(kernel.movementsFor(cancel.id("operationId"))).isZero();
        assertThat(kernel.balance(forgotten.wallet())).isEqualTo(new Balance("60.00", "40.00"));

        Response completed = succeeded(kernel.win(CASINO, forgotten.reservation(), "90.00", forgotten.key()));

        assertThat(completed.id("operationId")).isEqualTo(forgotten.operation());
        assertThat(kernel.journalsFor(forgotten.operation())).isOne();
        assertThat(kernel.count(
                        "ledger", "SELECT count(*) FROM journal WHERE reservation_id = ?", forgotten.reservation()))
                .isOne();
        assertThat(kernel.balance(forgotten.wallet())).isEqualTo(new Balance("150.00", "0.00"));
        kernel.assertReconciled(forgotten.wallet());
    }

    @Test
    void competingDecisionsSentTogetherSettleTheForgottenStakeExactlyOnce() throws Exception {
        ForgottenWin forgotten = forgottenWinQuarantinedAndReopened();

        List<Future<Response>> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int sender = 0; sender < 3; sender++) {
                answers.add(
                        threads.submit(() -> kernel.win(CASINO, forgotten.reservation(), "90.00", forgotten.key())));
                answers.add(threads.submit(() -> kernel.cancel(CASINO, forgotten.reservation(), key())));
                answers.add(threads.submit(() -> kernel.loss(CASINO, forgotten.reservation(), "40.00", key())));
            }
        }

        int settled = 0;
        for (Future<Response> future : answers) {
            Response answer = future.get();
            assertThat(answer.status()).as(answer.body().toString()).isIn(200, 202, 409);
            if (answer.status() != 409 && "REJECTED".equals(answer.text("status"))) {
                assertThat(answer.text("reason")).isEqualTo("HOLD_DECIDED");
            } else if ((answer.status() == 200 || answer.status() == 202)
                    && forgotten.operation().toString().equals(answer.text("operationId"))) {
                // 202 when another thread or the recovery worker already holds the saga lease: the answer is
                // then the pending state of the same operation, and the outcome is asserted below.
                settled++;
            }
        }
        // Only the quarantined intent is recognised as the forgotten operation, and the stake is settled once
        // however often it is sent. The assertions below are on the outcome and do not depend on timing.
        assertThat(settled).isPositive();
        succeeded(kernel.win(CASINO, forgotten.reservation(), "90.00", forgotten.key()));
        assertThat(kernel.journalsFor(forgotten.operation())).isOne();
        assertThat(kernel.count(
                        "ledger", "SELECT count(*) FROM journal WHERE reservation_id = ?", forgotten.reservation()))
                .isOne();
        assertThat(kernel.balance(forgotten.wallet())).isEqualTo(new Balance("150.00", "0.00"));
        kernel.assertReconciled(forgotten.wallet());
    }

    /** The Wallet is behind. A second reassertion finds nothing left to send, and nothing is applied twice. */
    @Test
    void aSecondReassertionAppliesNothingAndDuplicatesNothing() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        UUID deposit = succeeded(kernel.deposit(wallet, "25.00", key())).id("operationId");
        kernel.reserved(wallet, "40.00");
        scenario.incident();
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        scenario.reasserting();

        Response first = scenario.reassert();
        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        assertThat(first.body().get("settled").asBoolean()).isTrue();
        Balance after = kernel.balance(wallet);
        long movements = kernel.movementsFor(deposit);
        long holds = kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet);

        Response second = scenario.reassert();

        assertThat(second.status()).as(second.body().toString()).isEqualTo(200);
        assertThat(second.body().get("settled").asBoolean()).isTrue();
        assertThat(kernel.balance(wallet)).isEqualTo(after).isEqualTo(new Balance("85.00", "40.00"));
        assertThat(kernel.movementsFor(deposit)).isEqualTo(movements).isOne();
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet))
                .isEqualTo(holds)
                .isOne();
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("125.00");
    }
}
