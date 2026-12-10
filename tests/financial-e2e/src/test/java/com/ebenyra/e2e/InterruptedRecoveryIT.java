package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A recovery that is interrupted resumes from what was kept, and never invents progress. */
class InterruptedRecoveryIT {

    private Kernel kernel;
    private RestoreScenario scenario;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
        scenario = new RestoreScenario(kernel);
    }

    @AfterEach
    void stopServices() {
        kernel.walletLink.heal();
        TestControlPlane.shared().reachable(true);
        scenario.reopen();
        kernel.close();
    }

    @Test
    void anInterruptedReassertionResumesWithTheNextPassAfterARestartOfTransactions() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        succeeded(kernel.deposit(wallet, "25.00", key()));
        kernel.reserved(wallet, "40.00");
        scenario.incident();
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        scenario.reasserting();
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/credits");

        Response first = scenario.reassert();

        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        // An owner that does not answer is retried, never escalated (third review, M2): the first call ends
        // with the credit still to be retried, and nothing is on record as refused.
        assertThat(first.body().get("escalations").asInt()).isZero();
        assertThat(first.body().get("retrying").asLong()).isPositive();
        assertThat(first.body().get("settled").asBoolean()).isFalse();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        kernel.walletLink.heal();
        kernel.transactions.close();
        kernel.startTransactions();
        RestoreScenario.pause(1_500);

        Response second = scenario.reassert();

        assertThat(second.status()).as(second.body().toString()).isEqualTo(200);
        assertThat(second.body().get("settled").asBoolean()).isTrue();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("85.00", "40.00"));
        long passes = first.body().get("passes").asLong()
                + second.body().get("passes").asLong();
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM restore_pass WHERE incident_id = ?", scenario.incident))
                .isEqualTo(passes);
        assertThat(kernel.count(
                        "transactions", "SELECT max(pass) FROM restore_pass WHERE incident_id = ?", scenario.incident))
                .isEqualTo(passes);
        // The failure of the owner to answer raised no escalation, so there is nothing to supersede.
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM recovery_escalation WHERE incident_id = ?",
                        scenario.incident))
                .isZero();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM restore_step WHERE incident_id = ? AND outcome = 'RETRY'",
                        scenario.incident))
                .isPositive();
    }

    @Test
    void aReassertionWithoutALeaseRecordsNothing() {
        kernel.fundedWallet("100.00");
        scenario.incident();
        scenario.reasserting();
        TestControlPlane.shared().reachable(false);
        RestoreScenario.pause(5_000);

        Response refused = scenario.reassert();

        assertThat(refused.status()).as(refused.body().toString()).isEqualTo(503);
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM restore_pass WHERE incident_id = ?", scenario.incident))
                .isZero();
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM restore_step WHERE incident_id = ?", scenario.incident))
                .isZero();
    }
}
