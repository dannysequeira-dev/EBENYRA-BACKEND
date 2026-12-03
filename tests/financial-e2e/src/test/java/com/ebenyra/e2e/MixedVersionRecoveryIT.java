package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** Legacy and derived records in one restore: the derived ones roll forward, the legacy ones wait for a person. */
class MixedVersionRecoveryIT {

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
    void derivedEffectsAreRolledForwardAndOnlyTheLegacyOnesAreFound() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID legacy = UUID.fromString(
                Databases.value("transactions", "SELECT id FROM money_operation WHERE wallet_id = ?", wallet));
        LegacyRecoveryIT.makeLegacy(legacy);
        Databases.dump("wallet");
        succeeded(kernel.deposit(wallet, "25.00", key()));
        kernel.reserved(wallet, "40.00");
        scenario.incident();
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        scenario.reasserting();

        Response report = scenario.reassert();

        assertThat(report.status()).as(report.body().toString()).isEqualTo(200);
        assertThat(report.body().get("settled").asBoolean()).isTrue();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("85.00", "40.00"));
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_escalation WHERE operation_id = ?", legacy))
                .isPositive();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM recovery_escalation WHERE operation_id <> ? AND incident_id = ?",
                        legacy,
                        scenario.incident))
                .isZero();
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);

            assertThat(RestoreScenario.status(run)).as(run.body().toString()).isEqualTo("DISCREPANCIES");
            assertThat(scenario.kinds(reconciliation, wallet).stream().collect(Collectors.toSet()))
                    .containsExactly("LEGACY_UNVERIFIABLE");
        }
    }
}
