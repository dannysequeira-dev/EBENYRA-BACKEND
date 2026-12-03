package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The Wallet database alone is restored behind the others. These tests prove what reconciliation
 * detects. They do not prove prevention: until a run, a lost stake can be spent, which only a recovery
 * fence can stop.
 */
class WalletRestoreIT {

    private Kernel kernel;
    private RestoreScenario scenario;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
        if (scenario != null) {
            scenario.reopen();
        }
        kernel.close();
    }

    private void restoreWalletTo(Runnable lostWork) {
        Databases.dump("wallet");
        lostWork.run();
        Databases.dropAndRestore("wallet");
        // The drop cut the connections of the running Wallet; wait until it serves again.
        Kernel.await(
                () -> kernel.get(
                                Kernel.url(kernel.wallet),
                                Kernel.TRANSACTIONS,
                                "/internal/v1/wallets/" + UUID.randomUUID() + kernel.scopeQuery())
                        .status(),
                status -> status == 404);
    }

    private Response reconcile(ConfigurableApplicationContext reconciliation) {
        Response run = kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body());
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        return run;
    }

    private List<String> findings(ConfigurableApplicationContext reconciliation, UUID wallet) {
        Response listed = kernel.get(
                Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/discrepancies" + kernel.scopeQuery());
        return listed.body()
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

    /** FH-2: holds are not journaled, so balances and journals agree while the stake is gone. */
    @Test
    void aLostHoldIsNeverReportedAsPassedAndFreezesTheWallet() {
        UUID wallet = kernel.fundedWallet("100.00");
        restoreWalletTo(() -> kernel.reserved(wallet, "40.00"));
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("100.00");

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = reconcile(reconciliation);

            assertThat(run.text("status")).as(run.body().toString()).isEqualTo("DISCREPANCIES");
            assertThat(findings(reconciliation, wallet)).containsExactly("RESERVATION_WITHOUT_HOLD");
        }
        assertThat(frozen(wallet)).isTrue();
        assertThat(kernel.reserve(CASINO, wallet, "CASINO", "100.00", key()).text("reason"))
                .isEqualTo("WALLET_BLOCKED");
    }

    @Test
    void aLostCancellationLeavesAHoldThatContradictsItsReservation() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        restoreWalletTo(() -> succeeded(kernel.cancel(CASINO, reservation, key())));

        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            assertThat(reconcile(reconciliation).text("status")).isEqualTo("DISCREPANCIES");
            assertThat(findings(reconciliation, wallet)).containsExactly("RESERVATION_STATE_MISMATCH");
        }
        assertThat(frozen(wallet)).isTrue();
    }

    /**
     * Declared restore: the Wallet is behind. The recorded steps are sent again in the reassertion
     * phase, the credit and the hold return, and the recovery run passes.
     */
    @Test
    void aDeclaredRestoreRollsTheLostCreditAndHoldForward() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        succeeded(kernel.deposit(wallet, "25.00", key()));
        kernel.reserved(wallet, "40.00");
        scenario = new RestoreScenario(kernel);
        scenario.incident();
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
        scenario.reasserting();

        Response report = scenario.reassert();

        assertThat(report.status()).as(report.body().toString()).isEqualTo(200);
        assertThat(report.body().get("settled").asBoolean()).isTrue();
        assertThat(report.body().get("escalations").asInt())
                .as(Databases.rows(
                                "transactions",
                                "SELECT owner || ' ' || step || ' ' || reason FROM recovery_escalation WHERE incident_id = ?",
                                scenario.incident)
                        .toString())
                .isZero();
        assertThat(report.body().get("evidenceKept").asBoolean()).isTrue();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("85.00", "40.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("125.00");
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);

            assertThat(RestoreScenario.status(run)).as(run.body().toString()).isEqualTo("PASSED");
            assertThat(run.body().get("evidenceKept").asBoolean()).isTrue();
        }
    }

    /** A write that reasserts is refused by the database itself while the control plane is only restoring. */
    @Test
    void aReassertionIsRefusedByTheDatabaseWhileTheControlPlaneIsStillRestoring() throws Exception {
        UUID wallet = kernel.fundedWallet("100.00");
        scenario = new RestoreScenario(kernel);
        scenario.incident();
        TestControlPlane.shared().advance("FENCED");
        TestControlPlane.shared().advance("RESTORING");
        scenario.awaitGates("REASSERTING");
        assertThat(wallet).isNotNull();

        for (String leasePhase : new String[] {"RESTORING", "FENCED"}) {
            try (var connection = Kernel.connect("wallet", "wallet_app")) {
                connection.setAutoCommit(false);
                try (var statement = connection.createStatement()) {
                    statement.execute("SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text"
                            + " || ':REASSERT:" + leasePhase + "', true)");
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> statement.execute(
                                    "INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency) VALUES"
                                            + " (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(),"
                                            + " gen_random_uuid(), 'XTS')"))
                            .isInstanceOf(java.sql.SQLException.class)
                            .hasMessageContaining("RECOVERY_IN_PROGRESS");
                }
            }
        }
        try (var connection = Kernel.connect("wallet", "wallet_app")) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text"
                        + " || ':REASSERT:REASSERTING', true)");
                statement.execute("INSERT INTO wallet_account (id, tenant_id, book_id, player_ref, currency) VALUES"
                        + " (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'XTS')");
                connection.rollback();
            }
        }
    }
}
