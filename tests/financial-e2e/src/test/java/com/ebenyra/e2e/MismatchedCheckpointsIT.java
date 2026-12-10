package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Databases restored to different instants. What an owner holds and Transactions forgot is found,
 * isolated, and completed only by the original intent. It never moves money twice.
 */
class MismatchedCheckpointsIT {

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

    private void restoreTransactionsAnd(String owner) {
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        Databases.dropAndRestore(owner);
        if (owner.equals("wallet")) {
            scenario.awaitWallet();
        } else {
            scenario.awaitLedger();
        }
        kernel.startTransactions();
    }

    private void quarantineWhatWasFound(
            ConfigurableApplicationContext reconciliation, UUID wallet, UUID operation, String intent) {
        List<Map<String, Object>> findings = scenario.findings(reconciliation, wallet).stream()
                .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                .map(node -> Map.<String, Object>of(
                        "findingId", node.get("discrepancyId").asString(),
                        "category", "OPERATION",
                        "subject", operation,
                        "expectedOperation", operation,
                        "intentHash", intent))
                .toList();
        assertThat(findings).isNotEmpty();
        // The quarantine is the one that Reconciliation proposed for each finding, not one made up by the caller.
        scenario.findings(reconciliation, wallet).stream()
                .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                .forEach(node -> assertThat(node.get("quarantineProposal").asString())
                        .isEqualTo("OPERATION:" + operation + ":" + operation + ":" + intent));
        Response quarantined = scenario.quarantine(findings);
        assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
        assertThat(quarantined.body().get("evidenceKept").asBoolean()).isTrue();
    }

    private void finish(UUID wallet, UUID operation, String key) {
        Response conflicting = kernel.deposit(wallet, "30.00", key);
        assertThat(conflicting.status()).as(conflicting.body().toString()).isEqualTo(409);
        assertThat(conflicting.text("code")).isEqualTo("IDEMPOTENCY_CONFLICT");
        Response completed = succeeded(kernel.deposit(wallet, "25.00", key));
        assertThat(completed.id("operationId")).isEqualTo(operation);
        assertThat(kernel.journalsFor(operation)).isOne();
        assertThat(kernel.movementsFor(operation)).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("125.00");
    }

    /** Transactions and the Wallet are at the earlier instant; the Ledger is later. */
    @Test
    void aLedgerAheadOfTransactionsAndTheWalletIsFoundAndCompletedOnce() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.transactions.close();
        Databases.dump("transactions");
        Databases.dump("wallet");
        kernel.startTransactions();
        String key = key();
        UUID operation = succeeded(kernel.deposit(wallet, "25.00", key)).id("operationId");
        String intent = Databases.value("ledger", "SELECT intent_hash FROM journal WHERE operation_id = ?", operation);
        scenario.incident();
        restoreTransactionsAnd("wallet");
        scenario.reasserting();
        assertThat(scenario.reassert().status()).isEqualTo(200);
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);

            assertThat(RestoreScenario.status(run)).isEqualTo("DISCREPANCIES");
            assertThat(scenario.kinds(reconciliation, wallet)).contains("UNKNOWN_OPERATION");
            quarantineWhatWasFound(reconciliation, wallet, operation, intent);
        }
        scenario.reopen();

        finish(wallet, operation, key);
    }

    /** Transactions and the Ledger are at the earlier instant; the Wallet is later. */
    @Test
    void aWalletAheadOfTransactionsAndTheLedgerIsFoundAndCompletedOnce() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.transactions.close();
        Databases.dump("transactions");
        Databases.dump("ledger");
        kernel.startTransactions();
        String key = key();
        UUID operation = succeeded(kernel.deposit(wallet, "25.00", key)).id("operationId");
        String intent =
                Databases.value("wallet", "SELECT intent_hash FROM operation_claim WHERE operation_id = ?", operation);
        scenario.incident();
        restoreTransactionsAnd("ledger");
        scenario.reasserting();
        assertThat(scenario.reassert().status()).isEqualTo(200);
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);

            assertThat(RestoreScenario.status(run)).isEqualTo("DISCREPANCIES");
            assertThat(scenario.kinds(reconciliation, wallet)).contains("UNKNOWN_OPERATION");
            quarantineWhatWasFound(reconciliation, wallet, operation, intent);
        }
        scenario.reopen();

        finish(wallet, operation, key);
    }
}
