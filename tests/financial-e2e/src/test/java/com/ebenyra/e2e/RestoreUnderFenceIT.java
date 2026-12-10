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
            scenario.findings(reconciliation, wallet).stream()
                    .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                    .forEach(node -> assertThat(node.get("quarantineProposal").asString())
                            .isEqualTo("OPERATION:" + win + ":" + win + ":" + intent));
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

        for (Future<Response> future : answers) {
            Response answer = future.get();
            assertThat(answer.status()).as(answer.body().toString()).isIn(200, 202, 409);
            if (answer.status() == 409) {
                // Another decision of the reservation was being handled at that moment.
                assertThat(answer.text("code")).as(answer.body().toString()).isEqualTo("RESERVATION_STATE");
            } else if ("REJECTED".equals(answer.text("status"))) {
                assertThat(answer.text("reason")).isEqualTo("HOLD_DECIDED");
                // The forgotten operation itself is never the one that is refused.
                assertThat(answer.text("operationId"))
                        .isNotEqualTo(forgotten.operation().toString());
            }
        }
        // Whether a concurrent win was answered 200, 202 (another thread or the worker held the saga) or 409
        // (a loss or a cancellation held the reservation at that moment; observed in a gate, where all eight
        // other answers were 409 RESERVATION_STATE and the ninth a rejected loss) depends on timing. What does
        // not depend on timing is asserted next: the quarantined intent, sent again, is the operation that
        // completes, and the stake is settled once.
        succeeded(kernel.win(CASINO, forgotten.reservation(), "90.00", forgotten.key()));
        assertThat(kernel.journalsFor(forgotten.operation())).isOne();
        assertThat(kernel.count(
                        "ledger", "SELECT count(*) FROM journal WHERE reservation_id = ?", forgotten.reservation()))
                .isOne();
        assertThat(kernel.balance(forgotten.wallet())).isEqualTo(new Balance("150.00", "0.00"));
        kernel.assertReconciled(forgotten.wallet());
    }

    /** A quarantined reservation refuses every decision except the recorded one, through the real endpoints. */
    @Test
    void aReservationUnderRecoveryRefusesACompetingDecisionAtTheApi() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        UUID recorded = UUID.randomUUID();
        scenario.incident();
        scenario.reasserting();
        assertThat(scenario.reassert().status()).isEqualTo(200);
        scenario.reconciling();
        Response quarantined = scenario.quarantine(List.of(Map.<String, Object>of(
                "findingId",
                "f-" + UUID.randomUUID(),
                "category",
                "RESERVATION",
                "subject",
                reservation,
                "expectedOperation",
                recorded,
                "intentHash",
                "a".repeat(64))));
        assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
        scenario.reopen();

        Response win = kernel.win(CASINO, reservation, "90.00", key());
        assertThat(win.status()).as(win.body().toString()).isEqualTo(409);
        assertThat(win.text("code")).isEqualTo("RESERVATION_UNDER_RECOVERY");
        Response cancel = kernel.cancel(CASINO, reservation, key());
        assertThat(cancel.text("code")).isEqualTo("RESERVATION_UNDER_RECOVERY");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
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

    /** The whole deployment is reasserted only by a caller that holds the permission for every scope. */
    @Test
    void aCallerOfOneScopeCannotReassertEveryScopeAndAnotherIncidentIsRefusedBeforeAnythingIsWritten() {
        kernel.fundedWallet("10.00");
        scenario.incident();
        scenario.reasserting();
        UUID elsewhere = UUID.randomUUID();
        String path = "/v1/money/restore/reassertions";

        Response whole = kernel.post(
                kernel.transactionsUri(), Kernel.RESTORE_OPERATOR, path, Map.of("incidentId", scenario.incident));
        assertThat(whole.status()).as(whole.body().toString()).isEqualTo(403);
        // The permission for every scope passes that check and meets the next one: the incident.
        Response wrong = kernel.post(
                kernel.transactionsUri(), Kernel.RESTORE_ALL_OPERATOR, path, Map.of("incidentId", elsewhere));
        assertThat(wrong.status()).as(wrong.body().toString()).isEqualTo(409);
        assertThat(wrong.text("code")).isEqualTo("INCIDENT_MISMATCH");
        Response scopedWrong = kernel.post(
                kernel.transactionsUri(), Kernel.RESTORE_OPERATOR, path, kernel.body("incidentId", elsewhere));
        assertThat(scopedWrong.text("code")).isEqualTo("INCIDENT_MISMATCH");
        assertThat(kernel.count("transactions", "SELECT count(*) FROM restore_pass WHERE incident_id = ?", elsewhere))
                .isZero();
        assertThat(kernel.count("transactions", "SELECT count(*) FROM restore_step WHERE incident_id = ?", elsewhere))
                .isZero();

        scenario.reconciling();
        String finding = "f-" + UUID.randomUUID();
        Response quarantine = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body(
                        "incidentId",
                        elsewhere,
                        "findings",
                        List.of(Map.<String, Object>of(
                                "findingId",
                                finding,
                                "category",
                                "OPERATION",
                                "subject",
                                UUID.randomUUID(),
                                "expectedOperation",
                                UUID.randomUUID(),
                                "intentHash",
                                "a".repeat(64)))));
        assertThat(quarantine.status()).as(quarantine.body().toString()).isEqualTo(409);
        assertThat(quarantine.text("code")).isEqualTo("INCIDENT_MISMATCH");
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", finding))
                .isZero();
    }

    /** The findings of a quarantine are of one scope, which the credential of the caller must cover. */
    @Test
    void aQuarantineOfAScopeThatTheCredentialDoesNotCoverIsRefusedBeforeAnythingIsSentOrWritten() {
        kernel.fundedWallet("10.00");
        scenario.incident();
        scenario.reasserting();
        assertThat(scenario.reassert().status()).isEqualTo(200);
        scenario.reconciling();
        String finding = "f-" + UUID.randomUUID();
        List<Map<String, Object>> findings = List.of(Map.<String, Object>of(
                "findingId",
                finding,
                "category",
                "OPERATION",
                "subject",
                UUID.randomUUID(),
                "expectedOperation",
                UUID.randomUUID(),
                "intentHash",
                "a".repeat(64)));
        int before = TestControlPlane.shared().evidenceStatements().size();

        Response elsewhere = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body("incidentId", scenario.incident, "tenantId", UUID.randomUUID(), "findings", findings));
        assertThat(elsewhere.status()).as(elsewhere.body().toString()).isEqualTo(403);
        Response unnamed = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                Map.of("incidentId", scenario.incident, "findings", findings));
        assertThat(unnamed.status()).as(unnamed.body().toString()).isEqualTo(400);

        assertThat(TestControlPlane.shared().evidenceStatements()).hasSize(before);
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", finding))
                .isZero();
    }

    /** Two calls for one incident are serialized: each number its passes once and both are kept. */
    @Test
    void twoConcurrentReassertionsOfOneIncidentNumberTheirPassesOnceEach() throws Exception {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        kernel.reserved(wallet, "40.00");
        scenario.incident();
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        scenario.reasserting();

        List<Future<Response>> calls = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            calls.add(threads.submit(scenario::reassert));
            calls.add(threads.submit(scenario::reassert));
        }
        for (Future<Response> call : calls) {
            Response answer = call.get();
            assertThat(answer.status()).as(answer.body().toString()).isEqualTo(200);
            assertThat(answer.body().get("evidenceKept").asBoolean()).isTrue();
        }
        long passes = kernel.count(
                "transactions", "SELECT count(*) FROM restore_pass WHERE incident_id = ?", scenario.incident);
        long distinct = kernel.count(
                "transactions",
                "SELECT count(DISTINCT pass) FROM restore_pass WHERE incident_id = ?",
                scenario.incident);
        assertThat(passes).isEqualTo(distinct).isGreaterThanOrEqualTo(2);
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
    }
}
