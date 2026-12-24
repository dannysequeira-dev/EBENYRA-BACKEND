package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Recovery-mode reconciliation against the real owners: what it finds when a database was restored
 * behind another, that it never passes on missing or inconsistent evidence, and that the evidence it
 * hands to the control plane is the evidence the control plane parses.
 */
class RecoveryEvidenceIT {

    private Kernel kernel;
    /** The incident that the lease names; a recovery run of another one is refused. */
    private UUID incident;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
        TestControlPlane.shared().clearEvidence();
        TestControlPlane.shared().answerEvidenceWith(200);
        TestControlPlane.shared().answerTicketsWith(200);
        incident = TestControlPlane.shared().incidentId();
    }

    @AfterEach
    void stopServices() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        kernel.close();
    }

    private Response recoveryRun(ConfigurableApplicationContext reconciliation) {
        Response run = kernel.post(
                Kernel.url(reconciliation),
                OPERATIONS,
                "/v1/reconciliation/recovery-runs",
                kernel.body("incidentId", incident, "checkpointSequence", 0));
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        return run;
    }

    private List<String> kinds(ConfigurableApplicationContext reconciliation, UUID wallet) {
        return kernel.get(
                        Kernel.url(reconciliation),
                        OPERATIONS,
                        "/v1/reconciliation/discrepancies" + kernel.scopeQuery())
                .body()
                .get("discrepancies")
                .valueStream()
                .filter(node -> wallet.toString().equals(node.get("walletId").asString()))
                .map(node -> node.get("kind").asString())
                .toList();
    }

    private boolean frozen(UUID wallet) {
        return kernel.count("wallet", "SELECT count(*) FROM wallet_account WHERE id = ? AND status = 'FROZEN'", wallet)
                == 1;
    }

    /** A wallet with a deposit, a reservation that was won and one that is still held. */
    private UUID busyWallet() {
        UUID wallet = kernel.fundedWallet("100.00");
        succeeded(kernel.win(CASINO, kernel.reserved(wallet, "20.00"), "50.00", key()));
        kernel.reserved(wallet, "10.00");
        return wallet;
    }

    @Test
    void aHealthyScopePassesAndStatesEvidenceThatTheControlPlaneParses() {
        busyWallet();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("run").get("status").asString()).isEqualTo("PASSED");
            assertThat(run.body().get("evidenceKept").asBoolean()).isTrue();
            assertThat(run.body().get("epoch").asLong())
                    .isEqualTo(TestControlPlane.shared().epoch());
            List<byte[]> statements = TestControlPlane.shared().evidenceStatements();
            assertThat(statements).hasSize(1);
            SubmittedEvidence parsed = SubmittedEvidence.parse(statements.getFirst());
            assertThat(parsed.incident()).isEqualTo(incident);
            assertThat(parsed.item()).isInstanceOf(EvidenceItem.Run.class);
            EvidenceItem.Run stated = (EvidenceItem.Run) parsed.item();
            assertThat(stated.status()).isEqualTo(EvidenceItem.RunStatus.PASSED);
            // A run/3: it states the ticket that it asked for before it read anything, what it counted, and the
            // pending operations that it read (none: the wallets of this test have no unfinished operation).
            assertThat(stated.legacy()).isFalse();
            assertThat(stated.pending()).isEqualTo(new EvidenceItem.Run.Pending(0, EvidenceSet.EMPTY_DIGEST));
            assertThat(stated.runSequence()).isPositive();
            assertThat(stated.counters().unexamined()).isZero();
            assertThat(stated.counters().consistent()).isPositive();
            assertThat(TestControlPlane.shared().ticketRequests())
                    .contains(kernel.scopeQuery().replace("?tenantId=", "").replace("&bookId=", "."));
            assertThat(stated.scope())
                    .isEqualTo(kernel.scopeQuery().replace("?tenantId=", "").replace("&bookId=", "."));
            assertThat(new String(statements.getFirst(), StandardCharsets.UTF_8))
                    .contains("run-digest=" + run.text("evidenceDigest") + "\n");
        }
    }

    @Test
    void evidenceThatTheControlPlaneRefusesIsReportedNotHidden() {
        busyWallet();
        TestControlPlane.shared().answerEvidenceWith(409);
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("evidenceKept").asBoolean()).isFalse();
            assertThat(run.text("evidenceReceipt")).isEqualTo("REFUSED_409");
        }
    }

    /** A run that cannot be ordered among the others of its scope is no evidence: it fails and states nothing. */
    @Test
    void aRunThatCannotGetATicketIsFailedAndNeverPassedAndStatesNothing() {
        busyWallet();
        for (int status : List.of(503, 409)) {
            TestControlPlane.shared().clearEvidence();
            TestControlPlane.shared().answerTicketsWith(status);
            try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
                Response run = recoveryRun(reconciliation);

                assertThat(run.body().get("run").get("status").asString()).isEqualTo("FAILED");
                assertThat(run.body().get("evidenceKept").asBoolean()).isFalse();
                assertThat(run.text("evidenceReceipt")).isEqualTo("NO_TICKET");
                assertThat(TestControlPlane.shared().evidenceStatements()).isEmpty();
                UUID runId = UUID.fromString(run.body().get("run").get("runId").asString());
                assertThat(kernel.count(
                                "reconciliation",
                                "SELECT count(*) FROM reconciliation_run WHERE id = ? AND status = 'FAILED'"
                                        + " AND run_sequence IS NULL AND evidence_digest IS NULL",
                                runId))
                        .isOne();
            }
        }
    }

    @Test
    void onlyOneRecoveryRunOfAnIncidentAndScopeCanBeRunning() throws Exception {
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            assertThat(reconciliation.isRunning()).isTrue();
        }
        UUID tenant = UUID.randomUUID();
        UUID book = UUID.randomUUID();
        UUID someIncident = UUID.randomUUID();
        try (var connection = Kernel.connect("reconciliation", "reconciliation_app")) {
            connection.setAutoCommit(false);
            Kernel.admit(connection, "RECONCILE");
            try (var statement = connection.createStatement()) {
                String insert = "INSERT INTO reconciliation_run (id, tenant_id, book_id, requested_by, status, mode,"
                        + " recovery_epoch, incident_id, checkpoint_sequence) VALUES (gen_random_uuid(), '%s',"
                        + " '%s', 'x', 'RUNNING', 'RECOVERY', 1, '%s', 0)";
                statement.execute(String.format(insert, tenant, book, someIncident));
                // Another scope, another incident and a routine run are not in its way.
                statement.execute(String.format(insert, tenant, UUID.randomUUID(), someIncident));
                statement.execute(String.format(insert, tenant, book, UUID.randomUUID()));
                statement.execute("INSERT INTO reconciliation_run (id, tenant_id, book_id, requested_by, status)"
                        + " VALUES (gen_random_uuid(), '" + tenant + "', '" + book + "', 'x', 'RUNNING')");
                statement.execute("SAVEPOINT second");
                org.assertj.core.api.Assertions.assertThatThrownBy(
                                () -> statement.execute(String.format(insert, tenant, book, someIncident)))
                        .isInstanceOf(java.sql.SQLException.class)
                        .hasMessageContaining("reconciliation_one_running_recovery_run");
                statement.execute("ROLLBACK TO SAVEPOINT second");
                // Once the first one has ended, the next one may start.
                statement.execute("UPDATE reconciliation_run SET status = 'FAILED', finished_at = now()"
                        + " WHERE incident_id = '" + someIncident + "' AND tenant_id = '" + tenant
                        + "' AND book_id = '" + book + "' AND mode = 'RECOVERY'");
                statement.execute(String.format(insert, tenant, book, someIncident));
                // Only a recovery run holds a ticket.
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> statement.execute(
                                "UPDATE reconciliation_run SET run_sequence = 1 WHERE mode = 'ROUTINE' AND tenant_id = '"
                                        + tenant + "'"))
                        .isInstanceOf(java.sql.SQLException.class)
                        .hasMessageContaining("routine_run_has_no_ticket");
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void aRunThatCannotReadAnOwnerIsFailedAndNeverPassed() {
        busyWallet();
        kernel.walletLink.inject(FaultProxy.Mode.NOT_DELIVERED, "/recovery-evidence");
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("run").get("status").asString()).isEqualTo("FAILED");
        }
    }

    @Test
    void anOperationThatTransactionsForgotIsUnknownToItAndTheWalletIsFrozen() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        succeeded(kernel.deposit(wallet, "25.00", key()));
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
            assertThat(kinds(reconciliation, wallet)).contains("UNKNOWN_OPERATION");
        }
        assertThat(frozen(wallet)).isTrue();
        assertThat(TestControlPlane.shared().evidenceStatements()).hasSize(1);
        assertThat(new String(TestControlPlane.shared().evidenceStatements().getFirst(), StandardCharsets.UTF_8))
                .contains("status=DISCREPANCIES\n")
                .contains("finding=");
    }

    @Test
    void theSameKeyWithAnotherAmountAfterTheRestoreIsAnIntentConflict() {
        UUID wallet = kernel.fundedWallet("100.00");
        String idempotencyKey = key();
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        succeeded(kernel.deposit(wallet, "25.00", idempotencyKey));
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();
        Response conflicting = kernel.deposit(wallet, "30.00", idempotencyKey);
        assertThat(conflicting.text("status")).isNotEqualTo("SUCCEEDED");

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
            assertThat(kinds(reconciliation, wallet)).contains("INTENT_MISMATCH");
        }
        assertThat(frozen(wallet)).isTrue();
    }

    /**
     * The Wallet and the Ledger are restored to before wallet W existed, while Transactions still records its
     * deposit and its reservation. Neither owner lists W, so a run that only examined what the Wallet lists would
     * examine nothing and pass. It must find that Transactions depends on a wallet that the Wallet does not know.
     */
    @Test
    void aWalletThatOnlyTransactionsStillRecordsIsNeverPassedOver() {
        RestoreScenario scenario = new RestoreScenario(kernel);
        Databases.dump("wallet");
        Databases.dump("ledger");
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.reserved(wallet, "40.00");
        Databases.dropAndRestore("wallet");
        Databases.dropAndRestore("ledger");
        scenario.awaitWallet();
        scenario.awaitLedger();
        assertThat(Databases.value("wallet", "SELECT count(*) FROM wallet_account WHERE id = ?", wallet))
                .isEqualTo("0");

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
            assertThat(kinds(reconciliation, wallet)).containsExactly("MISSING_EFFECT");
            assertThat(run.body().get("run").get("discrepant").asInt()).isEqualTo(1);
        }
        assertThat(new String(TestControlPlane.shared().evidenceStatements().getFirst(), StandardCharsets.UTF_8))
                .contains("status=DISCREPANCIES\n");
    }

    /**
     * An operation that was rejected before it reached an owner, for a wallet that never existed, is recorded by
     * Transactions and says nothing about any owner. A run that treated its wallet as one that the Wallet forgot would
     * report a finding that no restore can resolve, and the incident could never be reopened.
     */
    @Test
    void aDepositRejectedBeforeItReachedAnOwnerIsNoWalletThatTheWalletForgot() {
        UUID neverExisted = UUID.randomUUID();
        Response rejected = kernel.deposit(neverExisted, "10.00", key());
        assertThat(rejected.text("status")).as(rejected.body().toString()).isEqualTo("REJECTED");
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM money_operation WHERE wallet_id = ? AND status = 'REJECTED'",
                        neverExisted))
                .isOne();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM step_receipt r JOIN money_operation o ON o.id = r.operation_id"
                                + " WHERE o.wallet_id = ?",
                        neverExisted))
                .isZero();

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = recoveryRun(reconciliation);

            assertThat(run.body().get("run").get("status").asString()).isEqualTo("PASSED");
            assertThat(run.body().get("run").get("discrepant").asInt()).isZero();
            assertThat(kinds(reconciliation, neverExisted)).isEmpty();
        }
    }

    /**
     * A recovery run that still has unfinished, uncertain or unanswered wallets, or a finding, cannot be stored
     * as passed. The check is the one that the first migration of the table put on every run; this makes it a
     * shown guarantee of recovery runs.
     */
    @Test
    void aRecoveryRunThatIsNotCleanCannotBeStoredAsPassed() throws Exception {
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            assertThat(reconciliation.isRunning()).isTrue();
        }
        for (String column : List.of("in_flight", "inconclusive", "uncertain", "findings")) {
            try (var connection = Kernel.connect("reconciliation", "reconciliation_app")) {
                connection.setAutoCommit(false);
                Kernel.admit(connection, "RECONCILE");
                try (var statement = connection.createStatement()) {
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> statement.execute(
                                    "INSERT INTO reconciliation_run (id, tenant_id, book_id, requested_by, status,"
                                            + " mode, recovery_epoch, incident_id, checkpoint_sequence, " + column
                                            + ", evidence_digest) VALUES (gen_random_uuid(), gen_random_uuid(),"
                                            + " gen_random_uuid(), 'x', 'PASSED', 'RECOVERY', 1, gen_random_uuid(),"
                                            + " 0, 1, repeat('a', 64))"))
                            .as(column)
                            .isInstanceOf(java.sql.SQLException.class)
                            .hasMessageContaining("violates check constraint");
                }
            }
        }
    }

    @Test
    void aFreezeLostInAWalletRestoreIsFoundAndAppliedAgainWithoutAnyoneAsking() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        kernel.reserved(wallet, "40.00");
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            // Drift that the run confirms: the reservation is real, and then its hold is lost.
            Databases.restoreKeepingTheDump("wallet");
            Kernel.await(
                    () -> kernel.get(
                                    Kernel.url(kernel.wallet),
                                    Kernel.TRANSACTIONS,
                                    "/internal/v1/wallets/" + UUID.randomUUID() + kernel.scopeQuery())
                            .status(),
                    status -> status == 404);
            Response first = recoveryRun(reconciliation);
            assertThat(first.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
            assertThat(frozen(wallet)).isTrue();
            long frozenSequence =
                    kernel.count("reconciliation", "SELECT max(freeze_sequence) FROM wallet_freeze_record");
            assertThat(frozenSequence).isPositive();

            // The Wallet is restored again, to the dump taken before the freeze.
            Databases.dropAndRestore("wallet");
            Kernel.await(
                    () -> kernel.get(
                                    Kernel.url(kernel.wallet),
                                    Kernel.TRANSACTIONS,
                                    "/internal/v1/wallets/" + UUID.randomUUID() + kernel.scopeQuery())
                            .status(),
                    status -> status == 404);
            assertThat(frozen(wallet)).isFalse();

            Response second = recoveryRun(reconciliation);

            assertThat(second.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
            assertThat(kinds(reconciliation, wallet)).contains("FREEZE_REGRESSION");
        }
        assertThat(frozen(wallet)).isTrue();
    }

    /**
     * A freeze that the run applied again after a regression is the new baseline. Sequences 1 to 3 were recorded,
     * the Wallet is restored to sequence 0, frozen again at 1, released by two people, and the next run finds no
     * regression: 1 is the baseline now, and the 3 before the restore no longer counts.
     */
    @Test
    void aGovernedReleaseAfterARegressionIsNotARegression() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        kernel.reserved(wallet, "40.00");
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Databases.restoreKeepingTheDump("wallet");
            new RestoreScenario(kernel).awaitWallet();
            for (int i = 0; i < 3; i++) {
                recoveryRun(reconciliation);
            }
            assertThat(kernel.count("reconciliation", "SELECT max(freeze_sequence) FROM wallet_freeze_record"))
                    .isEqualTo(3);

            Databases.dropAndRestore("wallet");
            new RestoreScenario(kernel).awaitWallet();
            Response regressed = recoveryRun(reconciliation);
            assertThat(kinds(reconciliation, wallet)).contains("FREEZE_REGRESSION");
            assertThat(frozen(wallet)).isTrue();

            Response request = kernel.post(
                    Kernel.url(kernel.wallet),
                    Kernel.RELEASE_MAKER,
                    "/internal/v1/wallets/" + wallet + "/unfreeze-requests",
                    kernel.body("reason", "reviewed after the restore"));
            assertThat(request.status()).as(request.body().toString()).isEqualTo(200);
            Response approval = kernel.post(
                    Kernel.url(kernel.wallet),
                    Kernel.RELEASE_CHECKER,
                    "/internal/v1/wallets/" + wallet + "/unfreeze-approvals",
                    kernel.body("requestId", request.id("requestId")));
            assertThat(approval.status()).as(approval.body().toString()).isEqualTo(200);
            assertThat(frozen(wallet)).isFalse();

            Response afterRelease = recoveryRun(reconciliation);

            UUID runId =
                    UUID.fromString(afterRelease.body().get("run").get("runId").asString());
            assertThat(regressed.body().get("run").get("runId").asString()).isNotEqualTo(runId.toString());
            assertThat(kernel.count(
                            "reconciliation",
                            "SELECT count(*) FROM discrepancy WHERE run_id = ? AND kind = 'FREEZE_REGRESSION'",
                            runId))
                    .isZero();
        }
    }
}
