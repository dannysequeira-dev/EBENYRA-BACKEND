package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.platform.core.Problem;
import com.ebenyra.recoverycontrol.adapter.out.persistence.JdbcIncidentEvidence;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * A control plane that kept {@code run/1} statements before migration V6 still reads its incident afterwards, and the
 * legacy runs never count. The database is migrated to V5, given legacy rows, and migrated to the end.
 */
class LegacyRunMigrationIT {

    private static final String DATABASE = "db_it_legacy_runs";
    private static final UUID INCIDENT = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    private static final EvidenceFixtures STATE = new EvidenceFixtures(INCIDENT, 1);

    private static Flyway flyway(String target) {
        var configuration = Flyway.configure()
                .dataSource(
                        "jdbc:postgresql://"
                                + System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost")
                                + ":5432/" + DATABASE,
                        "control_owner",
                        "control-owner-synthetic")
                .locations("classpath:db/recovery-control");
        return (target == null ? configuration : configuration.target(target)).load();
    }

    private static void insert(Connection connection, byte[] body, String kind, String key, long sequence)
            throws SQLException {
        SubmittedEvidence parsed = SubmittedEvidence.parseStored(body);
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO incident_evidence"
                + " (incident_id, kind, item_key, digest, body, log_seq) VALUES (?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, INCIDENT);
            statement.setString(2, kind);
            statement.setString(3, key);
            statement.setString(4, parsed.digest());
            statement.setBytes(5, body);
            statement.setLong(6, sequence);
            statement.executeUpdate();
        }
    }

    @Test
    void legacyRunsAreBackfilledReadAndNeverCount() throws Exception {
        ControlCluster.fresh(DATABASE);
        flyway("5").migrate();

        byte[] legacyPassed = STATE.legacyRun(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED");
        byte[] legacyDiscrepant = STATE.legacyRun(EvidenceFixtures.SCOPE_A, "run-2", 0, "DISCREPANCIES", "finding-1");
        byte[] pass = STATE.pass(1, 0);
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) VALUES ('"
                    + INCIDENT + "', 1, 'test', 'test')");
            insert(connection, legacyPassed, "RUN", EvidenceFixtures.SCOPE_A + "/run-1", 1);
            insert(connection, legacyDiscrepant, "RUN", EvidenceFixtures.SCOPE_A + "/run-2", 2);
            insert(connection, pass, "REASSERTION", "pass/1", 3);
        }

        flyway(null).migrate();

        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT kind, statement_version, run_scope, run_status,"
                        + " run_sequence, unexamined, discrepant, orphans, finding_count FROM incident_evidence"
                        + " ORDER BY log_seq")) {
            for (String kind : List.of("RUN", "RUN", "REASSERTION")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("kind")).isEqualTo(kind);
                // A legacy run is marked as version 1 and states no summary; the other kinds have no version.
                int version = rows.getInt("statement_version");
                assertThat(rows.wasNull() ? 0 : version).isEqualTo(kind.equals("RUN") ? 1 : 0);
                for (String column : List.of(
                        "run_scope",
                        "run_status",
                        "run_sequence",
                        "unexamined",
                        "discrepant",
                        "orphans",
                        "finding_count")) {
                    rows.getObject(column);
                    assertThat(rows.wasNull()).as(column).isTrue();
                }
            }
            assertThat(rows.next()).isFalse();
        }

        // The incident is still readable, through the same code that the control plane reads it with.
        DataSource app = new DriverManagerDataSource(
                "jdbc:postgresql://"
                        + System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost")
                        + ":5432/" + DATABASE,
                "control_app",
                "control-app-synthetic");
        var kept = new JdbcIncidentEvidence(JdbcClient.create(app)).of(INCIDENT);
        assertThat(kept.entries()).hasSize(3);
        assertThat(kept.entries().stream()
                        .map(entry -> entry.evidence().item())
                        .filter(EvidenceItem.Run.class::isInstance)
                        .map(EvidenceItem.Run.class::cast))
                .hasSize(2)
                .allMatch(EvidenceItem.Run::legacy);
        assertThatThrownBy(kept::requireEligible)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("EVIDENCE_INCOMPLETE"))
                .hasMessageContaining("legacy");

        // A legacy statement is never kept again, and a run row that states no version is refused.
        try (Connection connection = ControlCluster.connect(DATABASE, "control_app");
                Statement statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.execute("INSERT INTO incident_evidence (incident_id, kind, item_key,"
                            + " digest, body, log_seq, statement_version) VALUES ('" + INCIDENT
                            + "', 'RUN', 'x/run-9', repeat('0', 64), 'x'::bytea, 9, 1)"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("no longer kept");
            assertThatThrownBy(() -> statement.execute("INSERT INTO incident_evidence (incident_id, kind, item_key,"
                            + " digest, body, log_seq) VALUES ('" + INCIDENT
                            + "', 'RUN', 'x/run-9', repeat('0', 64), 'x'::bytea, 9)"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("incident_evidence_run_version");
        }
    }
}
