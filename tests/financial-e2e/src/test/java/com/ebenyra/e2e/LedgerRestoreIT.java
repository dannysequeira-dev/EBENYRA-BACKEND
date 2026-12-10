package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** The Ledger database alone is restored behind the others, in a declared recovery. */
class LedgerRestoreIT {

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

    @Test
    void aLostJournalIsRecreatedWithTheIdentityThatTheWalletAlreadyCites() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("ledger");
        Response deposit = succeeded(kernel.deposit(wallet, "25.00", key()));
        UUID operation = deposit.id("operationId");
        UUID journal = deposit.id("journalId");
        scenario.incident();
        Databases.dropAndRestore("ledger");
        scenario.awaitLedger();
        assertThat(kernel.journalsFor(operation)).isZero();
        scenario.reasserting();

        Response report = scenario.reassert();

        assertThat(report.status()).as(report.body().toString()).isEqualTo(200);
        assertThat(report.body().get("settled").asBoolean()).isTrue();
        assertThat(report.body().get("escalations").asInt()).isZero();
        assertThat(kernel.journalsFor(operation)).isOne();
        assertThat(kernel.count("ledger", "SELECT count(*) FROM journal WHERE id = ?", journal))
                .isOne();
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("125.00");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);

            assertThat(RestoreScenario.status(run)).as(run.body().toString()).isEqualTo("PASSED");
        }
    }
}
