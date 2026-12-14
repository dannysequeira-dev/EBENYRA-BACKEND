package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.adapter.out.persistence.JdbcIncidentEvidence;
import com.ebenyra.recoverycontrol.domain.EvidenceEntry;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * A control plane that kept statements before migrations V6 and V7 still reads its incident afterwards: the legacy
 * {@code run/1} statements never count, and the summary that migration V7 backfills from the statements says what the
 * statements say. The database is migrated to V5, given legacy rows, migrated to V6, given the kinds of statement that
 * V6 kept, and migrated to the end.
 */
class LegacyRunMigrationIT {

    private static final String DATABASE = "db_it_legacy_runs";
    private static final UUID INCIDENT = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    private static final EvidenceFixtures STATE = new EvidenceFixtures(INCIDENT, 1);

    private static String url() {
        return "jdbc:postgresql://"
                + System.getenv().getOrDefault("EBENYRA_TEST_CONTROL_DB_HOST", "localhost")
                + ":5432/" + DATABASE;
    }

    private static Flyway flyway(String target) {
        var configuration = Flyway.configure()
                .dataSource(url(), "control_owner", "control-owner-synthetic")
                .locations("classpath:db/recovery-control")
                // What the control plane sets from its validated configuration; the callback of the location needs
                // them.
                .placeholders(java.util.Map.of(
                        "evidenceMaxRunsPerScope", "20",
                        "evidenceMaxBytesPerIncident", "67108864",
                        "evidenceMaxFindingsPerIncident", "200000",
                        "ticketsMaxOutstandingPerScope", "5",
                        "ticketsMaxPerScope", "100"));
        return (target == null ? configuration : configuration.target(target)).load();
    }

    /** A row as migration V5 and V6 could hold it: nothing but what those versions had. */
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

    /** What a control plane of version V6 wrote for a run/2: the V6 summary columns with the statement. */
    private static void insertRun2(Connection connection, byte[] body, long sequence) throws SQLException {
        EvidenceItem.Run run = (EvidenceItem.Run) SubmittedEvidence.parse(body).item();
        try (Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq) VALUES ('" + INCIDENT
                    + "', '" + run.scope() + "', " + run.runSequence() + ", " + sequence + ")");
        }
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO incident_evidence"
                + " (incident_id, kind, item_key, digest, body, log_seq, statement_version, run_scope, run_status,"
                + " run_sequence, unexamined, discrepant, orphans, finding_count)"
                + " VALUES (?, 'RUN', ?, ?, ?, ?, 2, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, INCIDENT);
            statement.setString(2, run.key());
            statement.setString(3, SubmittedEvidence.parse(body).digest());
            statement.setBytes(4, body);
            statement.setLong(5, sequence);
            statement.setString(6, run.scope());
            statement.setString(7, run.status().name());
            statement.setLong(8, run.runSequence());
            statement.setLong(9, run.counters().unexamined());
            statement.setLong(10, run.counters().discrepant());
            statement.setLong(11, run.counters().orphans());
            statement.setLong(12, run.findingCount());
            statement.executeUpdate();
        }
    }

    @Test
    void legacyRunsAreBackfilledReadAndNeverCountAndEverySummaryIsWhatItsStatementSays() throws Exception {
        ControlCluster.fresh(DATABASE);
        flyway("5").migrate();

        byte[] legacyPassed = STATE.legacyRun(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED");
        byte[] legacyDiscrepant = STATE.legacyRun(EvidenceFixtures.SCOPE_A, "run-2", 0, "DISCREPANCIES", "finding-1");
        byte[] pass = STATE.legacyPass(1, 0);
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) VALUES ('"
                    + INCIDENT + "', 1, 'test', 'test')");
            insert(connection, legacyPassed, "RUN", EvidenceFixtures.SCOPE_A + "/run-1", 1);
            insert(connection, legacyDiscrepant, "RUN", EvidenceFixtures.SCOPE_A + "/run-2", 2);
            insert(connection, pass, "REASSERTION", "pass/1", 3);
        }

        // What a control plane of version V6 kept besides: a run/2 with findings and every other kind of statement.
        flyway("6").migrate();
        List<byte[]> keptByV6 = List.of(
                STATE.run2(1, EvidenceFixtures.SCOPE_B, "run-3", 0, "DISCREPANCIES", "finding-7", "finding-8!"),
                STATE.quarantine("finding-7"),
                STATE.applied("finding-7"),
                STATE.step("wallet", "operation-1", "APPLIED"),
                STATE.legacyPass(2, "ALL", 0, 0, "escalation-1", "escalation-2"),
                STATE.escalation("escalation-1", "ledger", "operation-2"),
                STATE.resolution("escalation-1", 2),
                STATE.review("escalation-2"));
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner")) {
            long sequence = 3;
            for (byte[] body : keptByV6) {
                SubmittedEvidence parsed = SubmittedEvidence.parse(body);
                sequence++;
                if (parsed.item() instanceof EvidenceItem.Run) {
                    insertRun2(connection, body, sequence);
                } else {
                    insert(
                            connection,
                            body,
                            parsed.item().kind().name(),
                            parsed.item().key(),
                            sequence);
                }
            }
        }

        flyway(null).migrate();

        // V11: every finding that was recorded has the slot of its place, from 1, in the order of its identifier.
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT run_key, string_agg(finding_id || '=' || ordinal, ',' ORDER BY ordinal) FROM run_finding"
                                + " GROUP BY run_key ORDER BY run_key")) {
            List<String> slots = new ArrayList<>();
            while (rows.next()) {
                slots.add(rows.getString(1) + " " + rows.getString(2));
            }
            assertThat(slots)
                    .contains(
                            EvidenceFixtures.SCOPE_A + "/run-2 finding-1=1",
                            EvidenceFixtures.SCOPE_B + "/run-3 finding-7=1,finding-8=2");
        }
        // V12: the limits are the ones that the migration was given, and the legacy rows are untouched by them.
        try (Connection connection = ControlCluster.connect(DATABASE, "control_app");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT max_runs_per_scope || ' ' || max_bytes_per_incident"
                        + " || ' ' || max_findings_per_incident || ' ' || max_outstanding_tickets || ' '"
                        + " || max_tickets_per_scope FROM recovery_limits")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).isEqualTo("20 67108864 200000 5 100");
        }

        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT kind, item_type, statement_version, run_scope,"
                        + " run_status, run_sequence, unexamined, finding_count, body_bytes, octet_length(body) AS n"
                        + " FROM incident_evidence WHERE log_seq <= 3 ORDER BY log_seq")) {
            for (String kind : List.of("RUN", "RUN", "REASSERTION")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("kind")).isEqualTo(kind);
                assertThat(rows.getInt("body_bytes")).isEqualTo(rows.getInt("n"));
                if (kind.equals("RUN")) {
                    // A legacy run states its scope, status and finding count; it states no sequence and no counters.
                    assertThat(rows.getInt("statement_version")).isEqualTo(1);
                    assertThat(rows.getString("run_scope")).isEqualTo(EvidenceFixtures.SCOPE_A);
                    assertThat(rows.getString("run_status")).isNotNull();
                    assertThat(rows.getObject("run_sequence")).isNull();
                    assertThat(rows.getObject("unexamined")).isNull();
                    assertThat(rows.getObject("finding_count")).isNotNull();
                } else {
                    assertThat(rows.getObject("statement_version")).isNull();
                    assertThat(rows.getString("item_type")).isEqualTo("REASSERTION_PASS");
                }
            }
        }

        DataSource app = new DriverManagerDataSource(url(), "control_app", "control-app-synthetic");
        var evidence = new JdbcIncidentEvidence(JdbcClient.create(app));
        EvidenceSet kept = evidence.summary(INCIDENT);
        assertThat(kept.entries()).hasSize(3 + keptByV6.size());
        List<EvidenceItem.Run> legacy = kept.entries().stream()
                .map(EvidenceEntry::item)
                .filter(EvidenceItem.Run.class::isInstance)
                .map(EvidenceItem.Run.class::cast)
                .filter(EvidenceItem.Run::legacy)
                .toList();
        assertThat(legacy).hasSize(2);
        assertThat(legacy).extracting(EvidenceItem.Run::findingCount).containsExactlyInAnyOrder(0L, 1L);
        assertThat(kept.findings()
                        .of(legacy.stream()
                                .filter(run -> run.findingCount() == 1)
                                .findFirst()
                                .orElseThrow()))
                .extracting(EvidenceItem.Run.Finding::id)
                .containsExactly("finding-1");

        // Every summary says what its statement says: the item read from the columns is the parsed item.
        List<EvidenceItem> expected = new ArrayList<>();
        for (byte[] body : keptByV6) {
            EvidenceItem item = SubmittedEvidence.parse(body).item();
            expected.add(item instanceof EvidenceItem.Run run ? withoutFindings(run) : item);
        }
        assertThat(kept.entries().stream().skip(3).map(EvidenceEntry::item).toList())
                .containsExactlyElementsOf(expected);
        EvidenceItem.Run backfilled = (EvidenceItem.Run) kept.entries().get(3).item();
        assertThat(kept.findings().of(backfilled))
                .containsExactlyInAnyOrderElementsOf(((EvidenceItem.Run)
                                SubmittedEvidence.parse(keptByV6.getFirst()).item())
                        .findings());
        assertThat(kept.entries().stream().skip(3).map(EvidenceEntry::epoch).distinct())
                .singleElement()
                .satisfies(epoch -> assertThat(epoch.value()).isEqualTo(1));
        // The digest of the summary is the digest of the statement.
        assertThat(evidence.statements(INCIDENT).stream()
                        .map(SubmittedEvidence::digest)
                        .toList())
                .containsExactlyElementsOf(
                        kept.entries().stream().map(EvidenceEntry::digest).toList());

        // V10: what a control plane of an earlier version kept states no inventory and no pending operation, and it is
        // never read as if it had: a pass/1 has no examination and a run/2 has no pending operations.
        assertThat(kept.entries().stream()
                        .map(EvidenceEntry::item)
                        .filter(EvidenceItem.ReassertionPass.class::isInstance)
                        .map(EvidenceItem.ReassertionPass.class::cast))
                .hasSize(2)
                .allSatisfy(oldPass -> assertThat(oldPass.examination()).isNull());
        assertThat(kept.entries().stream()
                        .map(EvidenceEntry::item)
                        .filter(EvidenceItem.Run.class::isInstance)
                        .map(EvidenceItem.Run.class::cast)
                        .filter(run -> !run.legacy()))
                .singleElement()
                .satisfies(oldRun -> assertThat(oldRun.pending()).isNull());
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "SELECT count(*) FROM incident_evidence WHERE"
                                + " run_pending_count IS NOT NULL OR pass_inventory_count IS NOT NULL OR op_class IS NOT NULL")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getLong(1)).isZero();
        }
        // The migrated incident goes on: a pass/2 and an operation/1 are kept beside the old statements, and read back.
        byte[] examinedPass = STATE.pass(3, "ALL", 0, 0, 0, EvidenceSet.EMPTY_DIGEST, 0, 0);
        byte[] examinedOperation = STATE.operation(
                3,
                "00000000-0000-4000-8000-00000000000a",
                EvidenceFixtures.SCOPE_A,
                "DEPOSIT",
                "LEDGER_POST",
                "LEDGER_POST",
                "UNDISPATCHED");
        long next = 20;
        for (byte[] body : List.of(examinedPass, examinedOperation)) {
            evidence.keep(SubmittedEvidence.parse(body), next++);
        }
        assertThat(evidence.summary(INCIDENT).entries().stream()
                        .skip(3 + keptByV6.size())
                        .map(EvidenceEntry::item))
                .containsExactly(
                        SubmittedEvidence.parse(examinedPass).item(),
                        SubmittedEvidence.parse(examinedOperation).item());

        // The incident is still readable, and the legacy runs never count.
        assertThatThrownBy(kept::requireEligible)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("EVIDENCE_INCOMPLETE"))
                .hasMessageContaining("legacy");

        // A legacy statement is never kept again, and a run row that states no version is refused.
        try (Connection connection = ControlCluster.connect(DATABASE, "control_app");
                Statement statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.execute("INSERT INTO incident_evidence (incident_id, kind, item_key,"
                            + " digest, body, log_seq, statement_version) VALUES ('" + INCIDENT
                            + "', 'RUN', 'x/run-9', repeat('0', 64), 'x'::bytea, 99, 1)"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> statement.execute("INSERT INTO incident_evidence (incident_id, kind, item_key,"
                            + " digest, body, log_seq, item_type, body_bytes, statement_epoch) VALUES ('" + INCIDENT
                            + "', 'RUN', 'x/run-9', repeat('0', 64), 'x'::bytea, 99, 'RUN', 1, 1)"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("incident_evidence_run_version");
        }
    }

    private static EvidenceItem.Run withoutFindings(EvidenceItem.Run run) {
        return new EvidenceItem.Run(
                run.scope(),
                run.runId(),
                run.runSequence(),
                run.checkpoint(),
                run.status(),
                run.runDigest(),
                run.counters(),
                run.findingCount(),
                List.of());
    }

    @Test
    void theMigrationThatNumbersTheFindingsStopsWhenARunStatesOtherFindingsThanItHas() throws Exception {
        ControlCluster.fresh(DATABASE);
        flyway("5").migrate();
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) VALUES ('"
                    + INCIDENT + "', 1, 'test', 'test')");
        }
        flyway("6").migrate();
        byte[] run = STATE.run2(1, EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2");
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner")) {
            insertRun2(connection, run, 1);
        }
        flyway("10").migrate();
        // Whoever lifts the guard can leave a run with fewer findings than it states; nothing can be numbered then.
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE run_finding DISABLE TRIGGER run_finding_append_only");
            statement.execute("DELETE FROM run_finding WHERE finding_id = 'finding-2'");
            statement.execute("ALTER TABLE run_finding ENABLE TRIGGER run_finding_append_only");
        }
        assertThatThrownBy(() -> flyway(null).migrate())
                .hasStackTraceContaining("states 2 findings and 1 are recorded: the findings cannot be numbered");
        // Nothing of V11 was applied: the table has no slot column and the old trigger is still there.
        try (Connection connection = ControlCluster.connect(DATABASE, "control_owner");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT count(*) FROM information_schema.columns"
                        + " WHERE table_name = 'run_finding' AND column_name = 'ordinal'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getLong(1)).isZero();
        }
    }
}
