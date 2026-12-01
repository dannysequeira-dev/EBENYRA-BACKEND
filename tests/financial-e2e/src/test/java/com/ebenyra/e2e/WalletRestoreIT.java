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

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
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
}
