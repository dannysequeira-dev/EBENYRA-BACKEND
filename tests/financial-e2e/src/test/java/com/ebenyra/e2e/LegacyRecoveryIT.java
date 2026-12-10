package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Records from before derived identities cannot be verified by anything. A recovery never rewrites them:
 * it escalates and quarantines them.
 */
class LegacyRecoveryIT {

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

    private static void asOwner(String database, String disabledTable, String sql, UUID operation) {
        try (Connection connection = Kernel.connect(database, database + "_owner");
                Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + disabledTable + " DISABLE TRIGGER USER");
            try (var update = connection.prepareStatement(sql)) {
                update.setObject(1, operation);
                update.executeUpdate();
            }
            statement.execute("ALTER TABLE " + disabledTable + " ENABLE TRIGGER USER");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Makes the effects of an operation look like those written before derived identities. */
    static void makeLegacy(UUID operation) {
        asOwner(
                "transactions",
                "money_operation",
                "UPDATE money_operation SET identity_version = NULL WHERE id = ?",
                operation);
        asOwner("wallet", "operation_claim", "DELETE FROM operation_claim WHERE operation_id = ?", operation);
        asOwner("ledger", "journal", "UPDATE journal SET intent_hash = NULL WHERE operation_id = ?", operation);
    }

    private static Set<String> kinds(List<tools.jackson.databind.JsonNode> findings) {
        return findings.stream().map(node -> node.get("kind").asString()).collect(Collectors.toSet());
    }

    @Test
    void legacyRecordsAreEscalatedAndQuarantinedAndNeverRewritten() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID legacy =
                Databases.rows("transactions", "SELECT id FROM money_operation WHERE wallet_id = ?", wallet).stream()
                        .map(UUID::fromString)
                        .findFirst()
                        .orElseThrow();
        makeLegacy(legacy);
        String intent =
                Databases.value("transactions", "SELECT payload_hash FROM money_operation WHERE id = ?", legacy);
        scenario.incident();
        scenario.reasserting();

        Response report = scenario.reassert();

        assertThat(report.status()).as(report.body().toString()).isEqualTo(200);
        assertThat(report.body().get("escalations").asInt()).isPositive();
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM recovery_escalation WHERE reason = 'LEGACY_UNVERIFIABLE' AND incident_id = ?",
                        scenario.incident))
                .isPositive();
        scenario.reconciling();
        try (ConfigurableApplicationContext reconciliation = kernel.startReconciliation()) {
            Response run = scenario.recoveryRun(reconciliation);

            assertThat(RestoreScenario.status(run)).as(run.body().toString()).isEqualTo("DISCREPANCIES");
            List<tools.jackson.databind.JsonNode> findings = scenario.findings(reconciliation, wallet);
            assertThat(kinds(findings)).containsExactly("LEGACY_UNVERIFIABLE");
            Response quarantined = scenario.quarantine(findings.stream()
                    .map(node -> Map.<String, Object>of(
                            "findingId", node.get("discrepancyId").asString(),
                            "category", "LEGACY",
                            "subject", legacy,
                            "expectedOperation", legacy,
                            "intentHash", intent))
                    .toList());
            assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
            assertThat(quarantined.body().get("quarantined").asInt()).isEqualTo(findings.size());
        }
        // Nothing was rewritten.
        assertThat(kernel.count(
                        "transactions",
                        "SELECT count(*) FROM money_operation WHERE id = ? AND identity_version IS NULL",
                        legacy))
                .isOne();
        assertThat(kernel.count(
                        "ledger",
                        "SELECT count(*) FROM journal WHERE operation_id = ? AND intent_hash IS NULL",
                        legacy))
                .isOne();
        assertThat(kernel.count("wallet", "SELECT count(*) FROM operation_claim WHERE operation_id = ?", legacy))
                .isZero();
        assertThatThrownBy(() -> Databases.execute("transactions", "DELETE FROM recovery_quarantine"))
                .isInstanceOf(IllegalStateException.class);
    }
}
