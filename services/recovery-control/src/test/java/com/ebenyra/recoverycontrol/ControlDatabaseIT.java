package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.identity.Digests;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What the control database enforces even if application code is wrong. Every successful change is
 * rolled back, so that the tests depend on no order.
 */
class ControlDatabaseIT {

    private static final String APP = "control_app";
    private static final String OWNER = "control_owner";

    private static final List<String> TABLES = List.of(
            "control_log",
            "control_head",
            "trust_document",
            "principal",
            "authority_key",
            "key_revocation",
            "backup_registration",
            "recovery_incident",
            "incident_evidence",
            "run_ticket",
            "incident_finding",
            "run_finding",
            "evidence_limit_breach",
            "recovery_limits",
            "run_ticket_refusal",
            "approval",
            "service_watermark",
            "lease_ack");

    @BeforeAll
    static void migrate() {
        // No trust root: this test only needs the migrated schema.
        ControlCluster.start("sandbox", "", "").close();
    }

    private static final String ENTRY =
            "INSERT INTO control_log (kind, body, actor) VALUES ('TEST', 'x'::bytea, 'test')";

    private static final String LATEST_ENTRY = "(SELECT max(seq) FROM control_log)";

    /** A head at the start, whether or not another test has already created one. */
    private static final List<String> HEAD = List.of(
            ENTRY,
            "INSERT INTO control_head (environment, deployment, epoch, log_seq, phase) VALUES ('sandbox',"
                    + " 'local-test', 0, " + LATEST_ENTRY + ", 'LEGACY') ON CONFLICT (singleton) DO NOTHING",
            ENTRY,
            "UPDATE control_head SET log_seq = " + LATEST_ENTRY);

    private static String head(String change) {
        return "UPDATE control_head SET " + change + ", log_seq = " + LATEST_ENTRY;
    }

    private static String phase(String phase) {
        return head("phase = '" + phase + "'");
    }

    /** A new epoch comes with its incident, as an initiation writes them. */
    private static final String FENCE = "WITH fenced AS (INSERT INTO recovery_incident (incident_id, epoch, reason,"
            + " initiated_by) SELECT gen_random_uuid(), epoch + 1, 'test', 'test' FROM control_head RETURNING"
            + " incident_id) UPDATE control_head SET phase = 'FENCING', epoch = epoch + 1, incident_id = (SELECT"
            + " incident_id FROM fenced), log_seq = " + LATEST_ENTRY;

    private static String bareApproval(String role) {
        return "INSERT INTO approval (approval_id, incident_id, role, principal_id, key_id, key_version, nonce,"
                + " statement, signature, statement_digest, evidence_digest, expires_at, state, log_seq) SELECT"
                + " gen_random_uuid(), incident_id, '" + role + "', 'p-" + role + "', 'k', 1,"
                + " md5(gen_random_uuid()::text), 'x'::bytea, 'x'::bytea, repeat('0', 64), repeat('0', 64), now(),"
                + " 'PENDING', 1 FROM control_head";
    }

    private static final String CONSUME = "UPDATE approval SET state = 'CONSUMED' WHERE state = 'PENDING'";

    /** The statements that precede an opening: one consumed approval of each role. */
    private static String[] authorized(String... then) {
        List<String> all = new ArrayList<>(List.of(bareApproval("TECHNICAL"), bareApproval("FINANCIAL"), CONSUME));
        Collections.addAll(all, then);
        return all.toArray(String[]::new);
    }

    private static final List<String> TO_AWAITING = List.of(
            FENCE,
            phase("FENCED"),
            phase("RESTORING"),
            phase("REASSERTING"),
            phase("RECONCILING"),
            phase("AWAITING_AUTHORIZATION"));

    private static List<String> statements(List<String> first, String... then) {
        List<String> all = new ArrayList<>(first);
        Collections.addAll(all, then);
        return all;
    }

    private static final String NEXT_SEQUENCE = "(SELECT latest_checkpoint_seq + 1 FROM control_head)";

    /** Registers one backup set and moves the head to its sequence, as one change. */
    private static List<String> checkpoint(char digest) {
        return List.of(
                "INSERT INTO backup_registration (manifest_digest, manifest, state, registered_by) VALUES"
                        + " (repeat('" + digest + "', 64), 'x'::bytea, 'PENDING', 'first')",
                "UPDATE backup_registration SET state = 'REGISTERED', checkpoint_seq = " + NEXT_SEQUENCE
                        + ", verification_digest = repeat('b', 64), verified_by = 'second'"
                        + " WHERE manifest_digest = repeat('" + digest + "', 64)",
                ENTRY,
                head("latest_checkpoint_seq = latest_checkpoint_seq + 1"));
    }

    private static List<String> atAwaiting(String... then) {
        return statements(statements(HEAD, TO_AWAITING.toArray(String[]::new)), then);
    }

    /** Runs the statements in one transaction, forces the deferred checks and rolls back. */
    private static void tryOut(String role, List<String> statements) throws SQLException {
        try (Connection connection = ControlCluster.connect(role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    statement.execute(sql);
                }
                statement.execute("SET CONSTRAINTS ALL IMMEDIATE");
            } finally {
                connection.rollback();
            }
        }
    }

    private static void assertAccepted(String role, List<String> statements) {
        assertThatCode(() -> tryOut(role, statements)).doesNotThrowAnyException();
    }

    private static void assertRejected(String role, String message, List<String> statements) {
        assertThatThrownBy(() -> tryOut(role, statements))
                .as("%s: %s", role, statements.getLast())
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    private static String value(String sql) throws SQLException {
        try (Connection connection = ControlCluster.connect(OWNER);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getString(1);
        }
    }

    @Test
    void theDatabaseNumbersAndChainsEveryLogEntry() throws Exception {
        String forged = "INSERT INTO control_log (seq, prev_digest, entry_digest, kind, body, actor, created_xact)"
                + " VALUES (9000, repeat('f', 64), repeat('e', 64), 'TEST', 'payload'::bytea, 'test', '1')";
        try (Connection connection = ControlCluster.connect(APP)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(ENTRY);
                statement.execute(forged);
                try (ResultSet rows = statement.executeQuery(
                        "SELECT seq, prev_digest, entry_digest FROM control_log ORDER BY seq DESC LIMIT 2")) {
                    rows.next();
                    long sequence = rows.getLong("seq");
                    String previous = rows.getString("prev_digest");
                    String digest = rows.getString("entry_digest");
                    rows.next();
                    assertThat(sequence).isEqualTo(rows.getLong("seq") + 1);
                    assertThat(previous).isEqualTo(rows.getString("entry_digest"));
                    ByteArrayOutputStream chained = new ByteArrayOutputStream();
                    chained.write((previous + "TEST").getBytes(StandardCharsets.UTF_8));
                    chained.write("payload".getBytes(StandardCharsets.UTF_8));
                    assertThat(digest).isEqualTo(HexFormat.of().formatHex(Digests.sha256(chained.toByteArray())));
                }
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void theLogIsAppendOnly() {
        for (String change : List.of("UPDATE control_log SET actor = 'other'", "DELETE FROM control_log")) {
            assertRejected(APP, "permission denied", List.of(ENTRY, change));
            assertRejected(OWNER, "append-only", List.of(ENTRY, change));
        }
        assertRejected(APP, "permission denied", List.of("TRUNCATE control_log CASCADE"));
    }

    @Test
    void noTableCanBeTruncatedEvenByItsOwner() {
        for (String table : TABLES) {
            assertRejected(OWNER, "append-only", List.of("TRUNCATE " + table + " CASCADE"));
            assertRejected(APP, "permission denied", List.of("TRUNCATE " + table + " CASCADE"));
        }
    }

    private static final String INCIDENT = "INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by)"
            + " VALUES ('00000000-0000-4000-8000-0000000000a1', 900, 'test', 'test')";

    private static String approval(String id, String role, String nonce, String state) {
        return "INSERT INTO approval (approval_id, incident_id, role, principal_id, key_id, key_version, nonce,"
                + " statement, signature, statement_digest, evidence_digest, expires_at, state, log_seq) VALUES"
                + " ('00000000-0000-4000-8000-0000000000" + id + "', '00000000-0000-4000-8000-0000000000a1', '"
                + role + "', 'p', 'k', 1, repeat('" + nonce + "', 32), 'x'::bytea, 'x'::bytea, repeat('0', 64),"
                + " repeat('0', 64), now(), '" + state + "', 1)";
    }

    private static final List<String> APPROVED = List.of(INCIDENT, approval("b1", "TECHNICAL", "1", "PENDING"));

    @Test
    void approvalsAreAppendOnly() {
        for (String change : List.of(
                "UPDATE approval SET statement = 'y'::bytea",
                "UPDATE approval SET evidence_digest = repeat('1', 64)",
                "UPDATE approval SET expires_at = now() + interval '1 day'",
                "DELETE FROM approval")) {
            assertRejected(APP, "permission denied", statements(APPROVED, change));
            assertRejected(OWNER, "append-only", statements(APPROVED, change));
        }
        for (String state : List.of("CONSUMED", "VOID")) {
            String decided = "UPDATE approval SET state = '" + state + "'";
            assertAccepted(APP, statements(APPROVED, decided));
            for (String again : List.of("PENDING", "CONSUMED", "VOID")) {
                assertRejected(
                        APP,
                        "cannot move from",
                        statements(APPROVED, decided, "UPDATE approval SET state = '" + again + "'"));
            }
        }
        assertRejected(APP, "must start pending", List.of(INCIDENT, approval("b2", "FINANCIAL", "2", "CONSUMED")));
        assertRejected(
                APP,
                "approval_one_pending_per_role",
                statements(APPROVED, approval("b2", "TECHNICAL", "2", "PENDING")));
        assertRejected(APP, "approval_nonce_key", statements(APPROVED, approval("b2", "FINANCIAL", "1", "PENDING")));
    }

    @Test
    void theHeadNeverDecreases() {
        List<String> raised = statements(HEAD, FENCE, FENCE, head("trust_version = trust_version + 2"));
        raised.addAll(checkpoint('c'));
        assertAccepted(APP, raised);
        for (String lower : List.of(
                "epoch = epoch - 1",
                "trust_version = trust_version - 1",
                "latest_checkpoint_seq = latest_checkpoint_seq - 1")) {
            assertRejected(APP, "never decreases", statements(raised, head(lower)));
            assertRejected(OWNER, "never decreases", statements(raised, head(lower)));
        }
        assertRejected(APP, "never decreases", statements(raised, "UPDATE control_head SET log_seq = log_seq - 1"));
        assertRejected(APP, "permission denied", statements(raised, "DELETE FROM control_head"));
        assertRejected(OWNER, "append-only", statements(raised, "DELETE FROM control_head"));
        assertRejected(APP, "permission denied", statements(HEAD, head("environment = 'other'")));
        assertRejected(OWNER, "identity is immutable", statements(HEAD, head("deployment = 'other'")));
    }

    @Test
    void theHeadMovesOnlyAlongThePhaseGraph() {
        // The whole path, with intake opening last, and a new incident from there.
        assertAccepted(APP, atAwaiting(phase("RECONCILING"), phase("AWAITING_AUTHORIZATION")));
        assertAccepted(
                APP,
                atAwaiting(authorized(
                        phase("OPEN"), head("intake = true"), FENCE.replace("SET ", "SET intake = false, "))));

        for (String shortcut : List.of("OPEN", "FENCED", "RECONCILING", "AWAITING_AUTHORIZATION")) {
            assertRejected(APP, "cannot move from", statements(HEAD, phase(shortcut)));
            if (!shortcut.equals("FENCED")) {
                assertRejected(APP, "cannot move from", statements(HEAD, FENCE, phase(shortcut)));
            }
        }
        assertRejected(APP, "only when fencing starts", statements(HEAD, phase("FENCING") + ", epoch = epoch + 2"));
        assertRejected(
                APP, "only when fencing starts", statements(HEAD, FENCE, head("epoch = epoch + 1, phase = 'FENCED'")));
        assertRejected(APP, "cannot move from", statements(HEAD, phase("FENCING")));
        assertRejected(APP, "reopens with intake closed", atAwaiting(head("phase = 'OPEN', intake = true")));
        assertRejected(
                APP,
                "only a new incident closes intake",
                atAwaiting(phase("OPEN"), head("intake = true"), head("intake = false")));
        assertRejected(APP, "reopens with intake closed", statements(HEAD, FENCE, head("intake = true")));
    }

    @Test
    void aNewHeadStartsBeforeAnyRecovery() {
        String open = "INSERT INTO control_head (environment, deployment, epoch, log_seq, phase) VALUES"
                + " ('sandbox', 'local-test', 1, " + LATEST_ENTRY + ", 'OPEN')";
        assertRejected(APP, "must start at the beginning", List.of(ENTRY, open));
    }

    @Test
    void aHeadChangeNeedsALogEntryOfItsOwnTransaction() throws SQLException {
        // Committed on its own, which changes nothing but the log.
        try (Connection connection = ControlCluster.connect(APP);
                Statement statement = connection.createStatement()) {
            statement.execute(ENTRY);
        }
        String earlier = value("SELECT max(seq) FROM control_log");

        assertRejected(
                APP,
                "a log entry of its own transaction",
                List.of("INSERT INTO control_head (environment, deployment, epoch, log_seq, phase) VALUES"
                        + " ('sandbox', 'local-test', 0, " + earlier + ", 'LEGACY')"
                        + " ON CONFLICT (singleton) DO UPDATE SET log_seq = excluded.log_seq"));
    }

    private static String registration(String state) {
        return "INSERT INTO backup_registration (manifest_digest, manifest, state, registered_by) VALUES"
                + " (repeat('a', 64), 'x'::bytea, '" + state + "', 'first')";
    }

    private static final String VERIFIED = "UPDATE backup_registration SET state = 'REGISTERED',"
            + " checkpoint_seq = " + NEXT_SEQUENCE + ", verification_digest = repeat('b', 64), verified_by = 'second'"
            + " WHERE manifest_digest = repeat('a', 64)";

    @Test
    void aCheckpointRegistrationIsDecidedOnceAndByAnotherActor() {
        List<String> pending = statements(HEAD, registration("PENDING"));
        assertAccepted(
                APP, statements(pending, VERIFIED, ENTRY, head("latest_checkpoint_seq = latest_checkpoint_seq + 1")));
        assertRejected(APP, "must start pending", List.of(registration("REJECTED")));
        assertRejected(APP, "violates check constraint", statements(pending, VERIFIED.replace("'second'", "'first'")));
        assertRejected(
                APP,
                "cannot move from",
                statements(pending, VERIFIED, "UPDATE backup_registration SET state = 'REJECTED'"));
        assertRejected(APP, "permission denied", statements(pending, "UPDATE backup_registration SET manifest = 'y'"));
        assertRejected(
                OWNER,
                "manifest is immutable",
                statements(pending, "UPDATE backup_registration SET manifest = 'y'::bytea"));
        assertRejected(OWNER, "append-only", statements(pending, "DELETE FROM backup_registration"));
    }

    @Test
    void theCheckpointSequenceAdvancesOnlyWithARegisteredSet() {
        assertAccepted(APP, statements(HEAD, checkpoint('c').toArray(String[]::new)));
        String needsASet = "needs a registered backup set";
        String advance = head("latest_checkpoint_seq = latest_checkpoint_seq + 1");
        assertRejected(APP, needsASet, statements(HEAD, ENTRY, advance));
        assertRejected(APP, needsASet, statements(HEAD, registration("PENDING"), ENTRY, advance));
        assertRejected(
                APP,
                needsASet,
                statements(
                        HEAD,
                        registration("PENDING"),
                        VERIFIED.replace(NEXT_SEQUENCE, "(SELECT latest_checkpoint_seq + 2 FROM control_head)"),
                        ENTRY,
                        head("latest_checkpoint_seq = latest_checkpoint_seq + 2")));
        assertRejected(
                APP,
                "needs the control head to reach its sequence",
                statements(HEAD, registration("PENDING"), VERIFIED));
    }

    private static final String CURRENT = "'00000000-0000-4000-8000-0000000000c1'";

    private static String incidentUpdate(String assignments) {
        return "UPDATE recovery_incident SET " + assignments + " WHERE incident_id = " + CURRENT;
    }

    /** A head fenced for an incident of the new epoch, as an initiation leaves it. */
    private static List<String> initiated(String... then) {
        return statements(
                statements(
                        HEAD,
                        "INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) SELECT " + CURRENT
                                + ", epoch + 1, 'test', 'test' FROM control_head",
                        head("phase = 'FENCING', epoch = epoch + 1, incident_id = " + CURRENT)),
                then);
    }

    private static List<String> after(List<String> first, String... then) {
        return statements(first, then);
    }

    @Test
    void anIncidentProgressesOnlyAsTheHeadAllows() {
        String declare = incidentUpdate("restored_services = '{}'");
        String freeze = incidentUpdate("evidence_digest = repeat('d', 64), control_head_at_freeze = '1:d'");
        String clear = incidentUpdate("evidence_digest = NULL, control_head_at_freeze = NULL");
        String reopen = incidentUpdate("reopened_log_seq = 1");
        List<String> fenced = initiated(ENTRY, phase("FENCED"));
        List<String> reconciling = after(
                fenced, declare, ENTRY, phase("RESTORING"), ENTRY, phase("REASSERTING"), ENTRY, phase("RECONCILING"));
        List<String> awaiting = after(reconciling, freeze, ENTRY, phase("AWAITING_AUTHORIZATION"));

        assertAccepted(APP, after(awaiting, clear, ENTRY, phase("RECONCILING"), freeze));
        assertAccepted(APP, after(awaiting, authorized(reopen, ENTRY, phase("OPEN"))));

        assertRejected(APP, "declared once, while fenced", initiated(declare));
        assertRejected(APP, "declared once, while fenced", after(fenced, declare, declare.replace("'{}'", "NULL")));
        assertRejected(APP, "frozen after reconciliation", after(fenced, declare, freeze));
        assertRejected(APP, "never rewritten", after(reconciling, freeze, clear));
        assertRejected(APP, "never rewritten", after(awaiting, freeze.replace("repeat('d', 64)", "repeat('e', 64)")));
        assertRejected(APP, "only while awaiting authorization", after(reconciling, freeze, reopen));
        assertRejected(APP, "reopened incident is immutable", after(awaiting, reopen, clear));
        assertRejected(APP, "only the current incident changes", after(initiated(), FENCE, declare));
        assertRejected(
                APP, "violates check constraint", after(fenced, incidentUpdate("restored_services = '{wallet}'")));
        assertRejected(
                APP,
                "must start without progress",
                List.of("INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by, restored_services)"
                        + " VALUES (" + CURRENT + ", 901, 'test', 'test', '{}')"));
        for (String origin : List.of("reason = 'other'", "epoch = 902", "initiated_at = now() - interval '1 day'")) {
            assertRejected(APP, "permission denied", initiated(incidentUpdate(origin)));
            assertRejected(OWNER, "origin of an incident is immutable", initiated(incidentUpdate(origin)));
        }
        assertRejected(OWNER, "append-only", initiated("DELETE FROM recovery_incident"));
    }

    @Test
    void theHeadOpensOnlyByConsumingOneApprovalOfEachRoleForItsIncident() {
        String open = phase("OPEN");
        String opens = "opens only by consuming one approval of each role";
        assertAccepted(APP, atAwaiting(authorized(open)));
        assertRejected(APP, opens, atAwaiting(open));
        assertRejected(APP, opens, atAwaiting(bareApproval("TECHNICAL"), CONSUME, open));
        // Two of one role.
        assertRejected(
                APP, opens, atAwaiting(bareApproval("TECHNICAL"), CONSUME, bareApproval("TECHNICAL"), CONSUME, open));
        // Voided, not consumed.
        assertRejected(
                APP,
                opens,
                atAwaiting(
                        bareApproval("TECHNICAL"),
                        bareApproval("FINANCIAL"),
                        "UPDATE approval SET state = 'VOID' WHERE state = 'PENDING'",
                        open));
        // Consumed for another incident.
        assertRejected(
                APP,
                opens,
                atAwaiting(
                        INCIDENT,
                        approval("b1", "TECHNICAL", "1", "PENDING"),
                        approval("b2", "FINANCIAL", "2", "PENDING"),
                        CONSUME,
                        open));
        // The runtime role cannot write the consuming transaction: the database stamps it.
        assertRejected(
                APP,
                "permission denied",
                atAwaiting(bareApproval("TECHNICAL"), "UPDATE approval SET consumed_xact = '1'"));
    }

    @Test
    void anEpochAdvancesOnlyTogetherWithItsIncident() {
        String bare = head("phase = 'FENCING', epoch = epoch + 1");
        String needed = "a new epoch needs its incident";
        assertAccepted(APP, statements(HEAD, FENCE));
        assertRejected(APP, needed, statements(HEAD, bare));
        // An incident of another epoch, and a head that does not name it.
        assertRejected(
                APP,
                needed,
                statements(
                        HEAD,
                        "INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) SELECT " + CURRENT
                                + ", epoch + 2, 'test', 'test' FROM control_head",
                        head("phase = 'FENCING', epoch = epoch + 1, incident_id = " + CURRENT)));
        assertRejected(
                APP,
                needed,
                statements(
                        HEAD,
                        "INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) SELECT " + CURRENT
                                + ", epoch + 1, 'test', 'test' FROM control_head",
                        bare));
    }

    @Test
    void aWatermarkNeverDecreasesAndKeepsItsEpoch() {
        List<String> seen = List.of("INSERT INTO service_watermark VALUES ('test-service', 10, 0, now())");
        // Another epoch has a floor of its own, however low.
        assertAccepted(APP, statements(seen, "INSERT INTO service_watermark VALUES ('test-service', 3, 1, now())"));
        assertRejected(APP, "permission denied", statements(seen, "UPDATE service_watermark SET floor_epoch = 1"));
        assertRejected(OWNER, "keeps its epoch", statements(seen, "UPDATE service_watermark SET floor_epoch = 1"));
        assertAccepted(APP, statements(seen, "UPDATE service_watermark SET max_seen = 11"));
        assertRejected(APP, "never decreases", statements(seen, "UPDATE service_watermark SET max_seen = 9"));
        assertRejected(APP, "permission denied", statements(seen, "DELETE FROM service_watermark"));
        assertRejected(OWNER, "append-only", statements(seen, "DELETE FROM service_watermark"));
    }

    private static String key(String id, int version, String principal, char digest) {
        return "INSERT INTO authority_key (key_id, key_version, principal_id, public_key, key_digest, not_before,"
                + " not_after, trust_version) VALUES ('" + id + "', " + version + ", '" + principal
                + "', 'x'::bytea, repeat('" + digest + "', 64), now(), now() + interval '1 day', 900)";
    }

    private static final List<String> REGISTRY = List.of(
            ENTRY,
            "INSERT INTO trust_document VALUES (900, repeat('9', 64), 'x', 'x', 'x', 'x', 'x', " + LATEST_ENTRY + ")",
            "INSERT INTO principal VALUES ('it-alice', 'it-subject-a', 'TECHNICAL')",
            "INSERT INTO principal VALUES ('it-bob', 'it-subject-b', 'FINANCIAL')",
            key("it-key", 1, "it-alice", 'a'));

    @Test
    void theRegistryKeepsAuthoritiesApartAndItsHistoryUnchanged() {
        // One principal rotates through versions of its identifier.
        assertAccepted(APP, statements(REGISTRY, key("it-key", 2, "it-alice", 'b')));
        assertRejected(APP, "belongs to another principal", statements(REGISTRY, key("it-key", 2, "it-bob", 'b')));
        assertRejected(APP, "authority_key_key_digest_key", statements(REGISTRY, key("it-other", 1, "it-bob", 'a')));
        assertRejected(
                APP,
                "principal_subject_key",
                statements(REGISTRY, "INSERT INTO principal VALUES ('it-carol', 'it-subject-a', 'FINANCIAL')"));
        assertRejected(
                APP,
                "principal_subject_normalised",
                statements(REGISTRY, "INSERT INTO principal VALUES ('it-dave', 'IT-Subject-A', 'FINANCIAL')"));
        assertRejected(
                APP,
                "principal_pkey",
                statements(REGISTRY, "INSERT INTO principal VALUES ('it-alice', 'it-subject-c', 'FINANCIAL')"));
        for (String table : List.of("trust_document", "principal", "authority_key")) {
            String delete = "DELETE FROM " + table;
            assertRejected(APP, "permission denied", statements(REGISTRY, delete));
            assertRejected(OWNER, "append-only", statements(REGISTRY, delete));
        }
        assertRejected(OWNER, "append-only", statements(REGISTRY, "UPDATE principal SET role = 'FINANCIAL'"));
        assertRejected(
                OWNER,
                "append-only",
                statements(REGISTRY, "UPDATE authority_key SET not_after = now() + interval '9 days'"));
    }

    private static String revoked(String reason, char nonce) {
        return "INSERT INTO key_revocation (key_id, key_version, reason, effective_at, statement, signature, nonce,"
                + " log_seq) VALUES ('it-key', 1, '" + reason + "', now(), 'x'::bytea, 'x'::bytea, repeat('"
                + nonce + "', 32), " + LATEST_ENTRY + ")";
    }

    @Test
    void aRevocationIsRecordedOncePerReasonAndNeverChanged() {
        List<String> rotated = statements(REGISTRY, revoked("ROTATED", '1'));
        assertAccepted(APP, statements(rotated, revoked("COMPROMISED", '2')));
        assertRejected(APP, "key_revocation_pkey", statements(rotated, revoked("ROTATED", '2')));
        assertRejected(APP, "key_revocation_nonce_key", statements(rotated, revoked("COMPROMISED", '1')));
        assertRejected(APP, "key_revocation_reason_known", statements(REGISTRY, revoked("BORED", '1')));
        for (String change : List.of("UPDATE key_revocation SET reason = 'PERSONNEL'", "DELETE FROM key_revocation")) {
            assertRejected(APP, "permission denied", statements(rotated, change));
            assertRejected(OWNER, "append-only", statements(rotated, change));
        }
        assertRejected(APP, "approval_role_known", List.of(INCIDENT, approval("b9", "OPERATOR", "9", "PENDING")));
    }

    @Test
    void theRuntimeRoleHasOnlyTheListedPrivileges() throws SQLException {
        assertRejected(APP, "permission denied", List.of("CREATE TABLE intruder (id int)"));
        assertRejected(APP, "permission denied", List.of("SELECT * FROM flyway_schema_history"));
        assertRejected(APP, "must be owner", List.of("ALTER TABLE control_log DISABLE TRIGGER ALL"));
        assertThat(value("SELECT string_agg(table_name || ':' || privilege_type, ',' ORDER BY table_name,"
                        + " privilege_type) FROM information_schema.role_table_grants WHERE grantee = 'control_app'"
                        + " AND privilege_type NOT IN ('SELECT', 'INSERT')"))
                .isNull();
        assertThat(value("SELECT string_agg(DISTINCT table_name, ',' ORDER BY table_name) FROM"
                        + " information_schema.column_privileges WHERE grantee = 'control_app'"
                        + " AND privilege_type = 'UPDATE'"))
                .isEqualTo(
                        "approval,backup_registration,control_head,lift_authorization,recovery_incident,service_watermark");
        // The authorization of a lift changes once, by being stated as applied, and by nothing else (ADR-021).
        assertThat(value("SELECT string_agg(column_name, ',' ORDER BY column_name COLLATE \"C\") FROM"
                        + " information_schema.column_privileges WHERE grantee = 'control_app'"
                        + " AND privilege_type = 'UPDATE' AND table_name = 'lift_authorization'"))
                .isEqualTo("applied_digest,applied_log_seq");
        assertThat(value("SELECT string_agg(column_name, ',' ORDER BY column_name COLLATE \"C\") FROM"
                        + " information_schema.column_privileges WHERE grantee = 'control_app'"
                        + " AND privilege_type = 'UPDATE' AND table_name = 'recovery_incident'"))
                .isEqualTo("control_head_at_freeze,evidence_digest,reopened_log_seq,restore_checkpoint_seq,"
                        + "restore_expected_scopes,restore_scope_basis,restore_scopes,restored_services");
    }

    private static final String INCIDENT_ID = "'00000000-0000-4000-8000-0000000000a1'";

    private static String ticket(String scope, int sequence) {
        return "INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq) VALUES (" + INCIDENT_ID + ", '"
                + scope + "', " + sequence + ", 1)";
    }

    /** One row of evidence as the control plane writes a run/2, with the summary columns as given. */
    private static String run(
            String key,
            String scope,
            String status,
            String sequence,
            String unexamined,
            String discrepant,
            String orphans,
            String findings) {
        String insert =
                "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type, body_bytes,"
                        + " statement_epoch, statement_version, run_scope, run_status, run_sequence, unexamined, discrepant,"
                        + " orphans, finding_count, run_id, run_digest, run_checkpoint, consistent, in_flight, uncertain,"
                        + " inconclusive) VALUES (" + INCIDENT_ID + ", 'RUN', '" + scope + "/" + key
                        + "', repeat('0', 64), 'x'::bytea, 1, 'RUN', 1, 1, 2, '" + scope + "', " + status + ", "
                        + sequence + ", " + unexamined + ", " + discrepant + ", " + orphans + ", " + findings + ", '"
                        + key
                        + "', repeat('0', 64), 0, 0, " + unexamined + ", 0, 0)";
        // A run states as many findings as are recorded for it: checked when the transaction commits.
        if (!findings.matches("[1-9][0-9]*")) {
            return insert;
        }
        // The run row first and its findings after it, in the same transaction: a finding needs a run that is visible.
        return insert + "; INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal, ordinal)"
                + " SELECT " + INCIDENT_ID + ", '" + scope + "/" + key + "', 'f-' || n, 'KIND', '-', n"
                + " FROM generate_series(1, " + findings + ") AS n";
    }

    private static List<String> ticketed(String... then) {
        return statements(List.of(INCIDENT, ticket("s", 1)), then);
    }

    @Test
    void aRunSummaryThatContradictsItsStatusIsRefusedByTheDatabase() {
        // What the checks accept: every status with the counters that it can have.
        assertAccepted(APP, ticketed(run("r1", "s", "'PASSED'", "1", "0", "0", "0", "0")));
        assertAccepted(APP, ticketed(run("r1", "s", "'DISCREPANCIES'", "1", "0", "2", "0", "2")));
        assertAccepted(APP, ticketed(run("r1", "s", "'DISCREPANCIES'", "1", "0", "0", "1", "1")));
        assertAccepted(APP, ticketed(run("r1", "s", "'INCONCLUSIVE'", "1", "3", "0", "0", "0")));
        assertAccepted(APP, ticketed(run("r1", "s", "'FAILED'", "1", "0", "0", "0", "0")));

        // A passed run left nothing unexamined, found nothing and names no finding.
        assertRejected(
                APP, "incident_evidence_run_examined", ticketed(run("r1", "s", "'PASSED'", "1", "1", "0", "0", "0")));
        assertRejected(
                APP,
                "incident_evidence_run_passed_is_clean",
                ticketed(run("r1", "s", "'PASSED'", "1", "0", "1", "0", "0")));
        assertRejected(
                APP,
                "incident_evidence_run_passed_is_clean",
                ticketed(run("r1", "s", "'PASSED'", "1", "0", "0", "1", "0")));
        assertRejected(
                APP,
                "incident_evidence_run_passed_is_clean",
                ticketed(run("r1", "s", "'PASSED'", "1", "0", "0", "0", "1")));
        // A run with discrepancies left nothing unexamined and found something.
        assertRejected(
                APP,
                "incident_evidence_run_examined",
                ticketed(run("r1", "s", "'DISCREPANCIES'", "1", "1", "2", "0", "2")));
        assertRejected(
                APP,
                "incident_evidence_run_discrepancies_found",
                ticketed(run("r1", "s", "'DISCREPANCIES'", "1", "0", "0", "0", "1")));
        assertRejected(
                APP,
                "incident_evidence_run_discrepancies_found",
                ticketed(run("r1", "s", "'DISCREPANCIES'", "1", "0", "1", "0", "0")));
        // The status is one of the four, the counts are not negative and a run/2 states every column.
        assertRejected(
                APP,
                "incident_evidence_run_status_known",
                ticketed(run("r1", "s", "'GREEN'", "1", "0", "0", "0", "0")));
        assertRejected(
                APP,
                "incident_evidence_run_counts_not_negative",
                ticketed(run("r1", "s", "'FAILED'", "1", "0", "-1", "0", "0")));
        assertRejected(APP, "incident_evidence_run_summary", ticketed(run("r1", "s", "NULL", "1", "0", "0", "0", "0")));
        assertRejected(
                APP, "incident_evidence_run_summary", ticketed(run("r1", "s", "'PASSED'", "1", "NULL", "0", "0", "0")));
        // A run row that states no version cannot be classified, and a row of another kind has no run summary.
        assertRejected(
                APP,
                "incident_evidence_run_version",
                ticketed("INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                        + " body_bytes, statement_epoch) VALUES (" + INCIDENT_ID
                        + ", 'RUN', 's/r1', repeat('0', 64), 'x'::bytea, 1, 'RUN', 1, 1)"));
        assertRejected(
                APP,
                "incident_evidence_run_",
                ticketed("INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                        + " body_bytes, statement_epoch, statement_version) VALUES (" + INCIDENT_ID
                        + ", 'ESCALATION', 'e-1', repeat('0', 64), 'x'::bytea, 1, 'ESCALATION', 1, 1, 2)"));
    }

    @Test
    void aRunIsKeptOnlyUnderTheHighestTicketOfItsScopeAndNeverAsALegacyStatement() {
        assertAccepted(
                APP,
                statements(
                        List.of(INCIDENT, ticket("s", 1), ticket("s", 2)),
                        run("r2", "s", "'PASSED'", "2", "0", "0", "0", "0")));
        // A lower ticket, a ticket that was never issued, and a scope with no ticket are refused.
        assertRejected(
                APP,
                "highest ticket",
                statements(
                        List.of(INCIDENT, ticket("s", 1), ticket("s", 2)),
                        run("r1", "s", "'PASSED'", "1", "0", "0", "0", "0")));
        assertRejected(APP, "highest ticket", ticketed(run("r5", "s", "'PASSED'", "5", "0", "0", "0", "0")));
        assertRejected(APP, "highest ticket", ticketed(run("r1", "other", "'PASSED'", "1", "0", "0", "0", "0")));
        // A run/1 is no longer kept.
        assertRejected(
                APP,
                "no longer kept",
                ticketed("INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                        + " body_bytes, statement_epoch, statement_version) VALUES (" + INCIDENT_ID
                        + ", 'RUN', 's/r1', repeat('0', 64), 'x'::bytea, 1, 'RUN', 1, 1, 1)"));
        // A sequence is used once in its scope, and rows are never changed.
        assertRejected(
                APP,
                "incident_evidence_run_sequence_once",
                ticketed(
                        run("r1", "s", "'PASSED'", "1", "0", "0", "0", "0"),
                        run("r1b", "s", "'FAILED'", "1", "0", "0", "0", "0")));
        assertRejected(
                APP,
                "permission denied",
                ticketed(
                        run("r1", "s", "'PASSED'", "1", "0", "0", "0", "0"),
                        "UPDATE incident_evidence SET run_status = 'FAILED'"));
    }

    @Test
    void ticketsOfAScopeAreGaplessAndNeverChanged() {
        assertAccepted(APP, statements(List.of(INCIDENT, ticket("s", 1), ticket("s", 2), ticket("t", 1))));
        assertRejected(APP, "exactly one above", statements(List.of(INCIDENT, ticket("s", 2))));
        assertRejected(APP, "exactly one above", statements(List.of(INCIDENT, ticket("s", 1), ticket("s", 3))));
        assertRejected(APP, "exactly one above", statements(List.of(INCIDENT, ticket("s", 1), ticket("s", 1))));
        for (String change : List.of("UPDATE run_ticket SET run_sequence = 9", "DELETE FROM run_ticket")) {
            assertRejected(APP, "permission denied", ticketed(change));
            assertRejected(OWNER, "append-only", ticketed(change));
        }
    }

    @Test
    void aFindingIdentifierBelongsToOneScopeOfAnIncident() {
        String first = "INSERT INTO incident_finding (incident_id, finding_id, scope) VALUES (" + INCIDENT_ID
                + ", 'f-1', 'a')";
        // Stated again in its own scope, as a later run of the scope may, it is the same finding.
        assertAccepted(
                APP,
                List.of(
                        INCIDENT,
                        first,
                        first + " ON CONFLICT (incident_id, finding_id, scope) DO NOTHING",
                        first.replace("'f-1'", "'f-2'").replace("'a'", "'b'")));
        assertRejected(APP, "used in one scope", List.of(INCIDENT, first, first.replace("'a'", "'b'")));
        for (String change : List.of("UPDATE incident_finding SET scope = 'b'", "DELETE FROM incident_finding")) {
            assertRejected(APP, "permission denied", List.of(INCIDENT, first, change));
            assertRejected(OWNER, "append-only", List.of(INCIDENT, first, change));
        }
    }

    /**
     * Sets a limit of the database the way that only the owner role can, runs the check and puts the default back.
     * The runtime role cannot do this: the limits are a table that it can only read.
     */
    private static void withLimit(String column, long value, Runnable check) {
        try (Connection connection = ControlCluster.connect(OWNER);
                Statement statement = connection.createStatement()) {
            statement.execute("UPDATE recovery_limits SET " + column + " = " + value);
            try {
                check.run();
            } finally {
                statement.execute("UPDATE recovery_limits SET max_runs_per_scope = 20,"
                        + " max_bytes_per_incident = 67108864, max_findings_per_incident = 200000,"
                        + " max_outstanding_tickets = 5, max_tickets_per_scope = 100");
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An escalation review of the given size, which is a row whose summary and body are about nothing else. */
    private static String review(String key, int bytes) {
        return "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                + " body_bytes, statement_epoch, escalation_id, review_disposition) VALUES (" + INCIDENT_ID
                + ", 'ESCALATION', '" + key + "/review', repeat('0', 64), convert_to(repeat('x', " + bytes
                + "), 'UTF8'), 1, 'ESCALATION_REVIEW', " + bytes + ", 1, '" + key + "', 'ACCEPTED')";
    }

    @Test
    void theDatabaseCountsTheRunsOfOneScopeFromTheSummary() {
        List<String> twenty = new ArrayList<>(List.of(INCIDENT));
        for (int n = 1; n <= 20; n++) {
            twenty.add(ticket("s", n));
            twenty.add(run("r" + n, "s", "'PASSED'", Integer.toString(n), "0", "0", "0", "0"));
        }
        // The default is 20 runs of a scope, superseded runs included.
        assertAccepted(APP, twenty);
        List<String> twentyOne = new ArrayList<>(twenty);
        twentyOne.add(ticket("s", 21));
        twentyOne.add(run("r21", "s", "'PASSED'", "21", "0", "0", "0", "0"));
        assertRejected(APP, "runs kept for one scope", twentyOne);
        // Another scope has its own count, and the limit is the one that the transaction was given.
        List<String> otherScope = new ArrayList<>(twenty);
        otherScope.add(ticket("t", 1));
        otherScope.add(run("r1", "t", "'PASSED'", "1", "0", "0", "0", "0"));
        assertAccepted(APP, otherScope);
        withLimit(
                "max_runs_per_scope",
                2,
                () -> assertRejected(
                        APP,
                        "runs kept for one scope",
                        statements(
                                List.of(INCIDENT, ticket("s", 1)),
                                run("r1", "s", "'PASSED'", "1", "0", "0", "0", "0"),
                                ticket("s", 2),
                                run("r2", "s", "'PASSED'", "2", "0", "0", "0", "0"),
                                ticket("s", 3),
                                run("r3", "s", "'PASSED'", "3", "0", "0", "0", "0"))));
    }

    @Test
    void theDatabaseCountsTheBytesAndTheFindingsOfOneIncidentFromTheSummary() {
        withLimit("max_bytes_per_incident", 1048576, () -> {
            assertAccepted(APP, List.of(INCIDENT, review("a", 600000)));
            assertRejected(
                    APP, "bytes kept for an incident", List.of(INCIDENT, review("a", 600000), review("b", 600000)));
        });
        // The size of one statement is the one of the parser, whatever limit the incident has.
        withLimit("max_bytes_per_incident", 268435456, () -> {
            assertAccepted(APP, List.of(INCIDENT, review("a", 1048576)));
            assertRejected(APP, "incident_evidence_body_bytes", List.of(INCIDENT, review("a", 1048577)));
        });
        // A row whose size is not the size of its body is refused.
        assertRejected(
                APP,
                "incident_evidence_body_bytes",
                List.of(INCIDENT, review("a", 10).replace("repeat('x', 10)", "repeat('x', 11)")));

        withLimit("max_findings_per_incident", 5, () -> {
            assertAccepted(
                    APP,
                    statements(
                            List.of(INCIDENT, ticket("s", 1)),
                            run("r1", "s", "'DISCREPANCIES'", "1", "0", "3", "0", "3")));
            assertRejected(
                    APP,
                    "findings stated in an incident",
                    statements(
                            List.of(INCIDENT, ticket("s", 1)),
                            run("r1", "s", "'DISCREPANCIES'", "1", "0", "3", "0", "3"),
                            ticket("s", 2),
                            run("r2", "s", "'DISCREPANCIES'", "2", "0", "3", "0", "3")));
        });
    }

    @Test
    void theRuntimeRoleCanNeitherChangeTheLimitsNorLiftThemWithASessionSetting() throws SQLException {
        // The limits are a row that the runtime role can read and nothing else.
        assertRejected(APP, "permission denied", List.of("UPDATE recovery_limits SET max_runs_per_scope = 100"));
        assertRejected(
                APP, "permission denied", List.of("INSERT INTO recovery_limits (max_runs_per_scope) VALUES (1)"));
        assertRejected(APP, "permission denied", List.of("DELETE FROM recovery_limits"));
        assertRejected(APP, "permission denied", List.of("TRUNCATE recovery_limits"));
        assertRejected(OWNER, "append-only", List.of("DELETE FROM recovery_limits"));
        assertRejected(OWNER, "append-only", List.of("TRUNCATE recovery_limits"));
        assertThat(value("SELECT has_table_privilege('control_app', 'public.recovery_limits', 'SELECT')::text"))
                .isEqualTo("true");
        assertThat(value("SELECT has_any_column_privilege('control_app', 'public.recovery_limits', 'UPDATE')::text"))
                .isEqualTo("false");
        // The settings that V7 read are no longer read: three runs are refused although the session asks for 100.
        List<String> asked = new ArrayList<>(List.of(INCIDENT));
        asked.add("SELECT set_config('ebenyra.evidence_max_runs_per_scope', '100', true)");
        withLimit("max_runs_per_scope", 2, () -> {
            asked.addAll(List.of(
                    ticket("s", 1),
                    run("r1", "s", "'PASSED'", "1", "0", "0", "0", "0"),
                    ticket("s", 2),
                    run("r2", "s", "'PASSED'", "2", "0", "0", "0", "0"),
                    ticket("s", 3),
                    run("r3", "s", "'PASSED'", "3", "0", "0", "0", "0")));
            assertRejected(APP, "runs kept for one scope", asked);
        });
        // A value above its hard ceiling, or at zero or below, is refused by the table whoever writes it.
        for (String change : List.of(
                "max_runs_per_scope = 101",
                "max_runs_per_scope = 0",
                "max_bytes_per_incident = 268435457",
                "max_bytes_per_incident = 1048575",
                "max_findings_per_incident = 1000001",
                "max_findings_per_incident = -1",
                "max_outstanding_tickets = 21",
                "max_outstanding_tickets = 0",
                "max_tickets_per_scope = 501",
                "max_tickets_per_scope = 4, max_outstanding_tickets = 5")) {
            assertRejected(OWNER, "violates check constraint", List.of("UPDATE recovery_limits SET " + change));
        }
        assertThat(value("SELECT count(*) FROM recovery_limits")).isEqualTo("1");
    }

    @Test
    void ticketsOfAScopeAreBoundedByTheOutstandingOnesAndByTheirTotal() {
        // Five outstanding tickets are allowed, the sixth is refused with the code that the application maps to 409.
        List<String> five = new ArrayList<>(List.of(INCIDENT));
        for (int n = 1; n <= 5; n++) {
            five.add(ticket("s", n));
        }
        assertAccepted(APP, five);
        assertRejected(APP, "outstanding tickets of one scope", statements(five, ticket("s", 6)));
        // Another scope has its own count.
        assertAccepted(APP, statements(five, ticket("t", 1)));
        // A kept run under the newest ticket resolves them: the count starts again above it.
        assertAccepted(
                APP,
                statements(five, run("r5", "s", "'PASSED'", "5", "0", "0", "0", "0"), ticket("s", 6), ticket("s", 7)));
        // A run kept under an older ticket than the newest is refused, so the tickets above it stay outstanding.
        assertRejected(APP, "highest ticket", statements(five, run("r3", "s", "'PASSED'", "3", "0", "0", "0", "0")));
        // The total that a scope may ever take.
        withLimit("max_tickets_per_scope", 7, () -> {
            List<String> seven = new ArrayList<>(List.of(INCIDENT));
            for (int n = 1; n <= 7; n++) {
                seven.add(ticket("s", n));
                if (n % 3 == 0) {
                    seven.add(run("r" + n, "s", "'PASSED'", Integer.toString(n), "0", "0", "0", "0"));
                }
            }
            assertAccepted(APP, seven);
            assertRejected(APP, "tickets that one scope of an incident takes", statements(seven, ticket("s", 8)));
        });
        // The gapless rule still comes first.
        assertRejected(APP, "exactly one above", statements(five, ticket("s", 7)));
    }

    @Test
    void aRunNeedsAllTheFindingsThatItStatesAtCommit() {
        // The findings are recorded in the same transaction as the run, and a run that names more than is recorded
        // is refused when the transaction commits.
        String claimed = "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                + " body_bytes, statement_epoch, statement_version, run_scope, run_status, run_sequence, unexamined,"
                + " discrepant, orphans, finding_count, run_id, run_digest, run_checkpoint, consistent, in_flight,"
                + " uncertain, inconclusive) VALUES (" + INCIDENT_ID
                + ", 'RUN', 's/r1', repeat('0', 64), 'x'::bytea, 1,"
                + " 'RUN', 1, 1, 2, 's', 'DISCREPANCIES', 1, 0, 2, 0, 2, 'r1', repeat('0', 64), 0, 0, 0, 0, 0)";
        assertRejected(APP, "findings are not all recorded", ticketed(claimed));
        assertAccepted(APP, ticketed(run("r1", "s", "'DISCREPANCIES'", "1", "0", "2", "0", "2")));
    }

    @Test
    void aLimitBreachIsAppendOnlyAndNamesALimit() {
        String breach = "INSERT INTO evidence_limit_breach (incident_id, log_seq, limit_name, scope, submission_digest)"
                + " VALUES (" + INCIDENT_ID + ", 1, 'RUNS_PER_SCOPE', 's', repeat('0', 64))";
        assertAccepted(APP, List.of(INCIDENT, breach));
        assertRejected(
                APP,
                "evidence_limit_breach_limit_name_check",
                List.of(INCIDENT, breach.replace("RUNS_PER_SCOPE", "X")));
        for (String change :
                List.of("UPDATE evidence_limit_breach SET scope = 'u'", "DELETE FROM evidence_limit_breach")) {
            assertRejected(APP, "permission denied", List.of(INCIDENT, breach, change));
            assertRejected(OWNER, "append-only", List.of(INCIDENT, breach, change));
        }
    }

    @Test
    void aDeclaredScopeListIsKeptOnceWithItsRestoreAndInOneOrder() {
        List<String> fenced = initiated(ENTRY, phase("FENCED"));
        List<String> registered = after(fenced, checkpoint('c').toArray(String[]::new));
        String declare = incidentUpdate(
                "restore_checkpoint_seq = 1, restored_services = '{wallet}', restore_scopes = '{a.b,c.d}'");
        assertAccepted(APP, after(registered, declare));
        assertAccepted(APP, after(registered, declare.replace("'{a.b,c.d}'", "NULL")));
        // Sorted in code unit order and without duplicates, so that a list has one text and one digest.
        assertRejected(
                APP, "recovery_incident_scopes_valid", after(registered, declare.replace("{a.b,c.d}", "{c.d,a.b}")));
        assertRejected(
                APP, "recovery_incident_scopes_valid", after(registered, declare.replace("{a.b,c.d}", "{a.b,a.b}")));
        assertRejected(APP, "recovery_incident_scopes_valid", after(registered, declare.replace("{a.b,c.d}", "{}")));
        assertRejected(APP, "recovery_incident_scopes_valid", after(registered, declare.replace("{a.b,c.d}", "{a/b}")));
        // The order is that of the bytes, so that an upper case letter comes before a lower case one.
        assertAccepted(APP, after(registered, declare.replace("{a.b,c.d}", "{B.1,a.1}")));
        assertRejected(
                APP, "recovery_incident_scopes_valid", after(registered, declare.replace("{a.b,c.d}", "{a.1,B.1}")));
        // A list belongs to a restore, and is declared with it once.
        assertRejected(
                APP,
                "recovery_incident_scopes_need_restore",
                after(fenced, incidentUpdate("restored_services = '{}', restore_scopes = '{a.b}'")));
        assertRejected(
                APP,
                "declared once, while fenced",
                after(
                        registered,
                        declare.replace(", restore_scopes = '{a.b,c.d}'", ""),
                        incidentUpdate("restore_scopes = '{a.b}'")));
        assertRejected(
                APP,
                "must start without progress",
                List.of("INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by, restore_scopes)"
                        + " VALUES (" + CURRENT + ", 901, 'test', 'test', '{a.b}')"));
    }

    @Test
    void noRoleOfAFinancialServiceExistsInTheControlCluster() {
        for (String service : List.of("wallet", "ledger", "transactions", "reconciliation")) {
            for (String role : List.of(service + "_app", service + "_owner")) {
                assertThatThrownBy(() -> ControlCluster.connect(role).close())
                        .as(role)
                        .isInstanceOf(SQLException.class);
            }
        }
    }

    // ---- ADR-024 slice H1-C: the summary of a pass/2, an operation/1 and a run/3 ----

    private static final String EMPTY_DIGEST = "'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855'";
    private static final String SOME_DIGEST = "repeat('a', 64)";

    /** A pass/2 row as the control plane writes it, with the inventory columns as given. */
    private static String pass2(
            String number,
            String progressed,
            String retrying,
            String count,
            String digest,
            String after,
            String examined) {
        return "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                + " body_bytes, statement_epoch, pass_no, pass_scope, progressed, retrying, escalations_stated,"
                + " escalations_digest, pass_inventory_count, pass_inventory_digest, pass_unfinished_after,"
                + " pass_examined) VALUES (" + INCIDENT_ID + ", 'REASSERTION', 'pass/" + number
                + "', repeat('0', 64), 'x'::bytea, 1, 'REASSERTION_PASS', 1, 1, " + number + ", 'ALL', " + progressed
                + ", " + retrying + ", 0, repeat('0', 64), " + count + ", " + digest + ", " + after + ", " + examined
                + ")";
    }

    /** An operation/1 row as the control plane writes it. */
    private static String operation(String pass, String id, String operationClass, String before, String after) {
        return "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type,"
                + " body_bytes, statement_epoch, pass_no, cmd_operation, op_scope, op_type, op_step_before,"
                + " op_step_after, op_class, op_receipts_digest) VALUES (" + INCIDENT_ID
                + ", 'REASSERTION', 'operation/" + pass + "/" + id + "', repeat('0', 64), 'x'::bytea, 1,"
                + " 'REASSERTION_OPERATION', 1, 1, " + pass + ", '" + id + "', 'a.b', 'DEPOSIT', " + before + ", "
                + after + ", " + operationClass + ", repeat('c', 64))";
    }

    /** A run/3 row that read the pending operations as given. */
    private static String run3(String count, String digest) {
        return "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type, body_bytes,"
                + " statement_epoch, statement_version, run_scope, run_status, run_sequence, unexamined, discrepant,"
                + " orphans, finding_count, run_id, run_digest, run_checkpoint, consistent, in_flight, uncertain,"
                + " inconclusive, run_pending_count, run_pending_digest) VALUES (" + INCIDENT_ID
                + ", 'RUN', 's/r1', repeat('0', 64), 'x'::bytea, 1, 'RUN', 1, 1, 2, 's', 'PASSED', 1, 0, 0, 0,"
                + " 0, 'r1', repeat('0', 64), 0, 0, 0, 0, 0, " + count + ", " + digest + ")";
    }

    @Test
    void aPassOfVersionTwoAndAnOperationAreKeptOnlyWithTheirSummaryColumnsConsistent() {
        // What the checks accept.
        assertAccepted(APP, List.of(INCIDENT, pass2("1", "0", "0", "0", EMPTY_DIGEST, "0", "0")));
        assertAccepted(APP, List.of(INCIDENT, pass2("1", "0", "0", "2", SOME_DIGEST, "2", "2")));
        // A pass that is not finished may examine fewer, or none.
        assertAccepted(APP, List.of(INCIDENT, pass2("1", "1", "0", "2", SOME_DIGEST, "2", "1")));
        assertAccepted(APP, List.of(INCIDENT, pass2("1", "0", "1", "2", SOME_DIGEST, "2", "0")));
        assertAccepted(
                APP, List.of(INCIDENT, operation("1", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'LEDGER_POST'")));
        assertAccepted(APP, List.of(INCIDENT, operation("1", "op-1", "'CONFIRMED'", "'WALLET_CREDIT'", "'DONE'")));

        // Never more examined than began, and the inventory is stated whole.
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "1", "1", "2", SOME_DIGEST, "2", "3")));
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "0", "0", "0", SOME_DIGEST, "0", "0")));
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "1", "0", "100001", SOME_DIGEST, "0", "0")));
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "0", "0", "1", SOME_DIGEST, "100001", "1")));
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "0", "0", "1", "'XYZ'", "1", "1")));
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "0", "0", "1", "NULL", "1", "1")));
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "0", "0", "1", SOME_DIGEST, "NULL", "1")));
        // A pass/1 states none of it: a part of it alone is refused.
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(INCIDENT, pass2("1", "0", "0", "NULL", SOME_DIGEST, "NULL", "NULL")));
        // The inventory belongs to a pass, and to nothing else.
        assertRejected(
                APP,
                "incident_evidence_pass_inventory",
                List.of(
                        INCIDENT,
                        review("e-1", 5)
                                .replace(
                                        "review_disposition)",
                                        "review_disposition, pass_inventory_count,"
                                                + " pass_inventory_digest, pass_unfinished_after, pass_examined)")
                                .replace("'ACCEPTED')", "'ACCEPTED', 0, " + EMPTY_DIGEST + ", 0, 0)")));

        // A pass that applied nothing and has nothing to retry examined every operation that it began with.
        assertRejected(
                APP,
                "incident_evidence_pass_finished_examined",
                List.of(INCIDENT, pass2("1", "0", "0", "2", SOME_DIGEST, "2", "1")));
        assertRejected(
                APP,
                "incident_evidence_pass_finished_examined",
                List.of(INCIDENT, pass2("1", "0", "0", "2", SOME_DIGEST, "2", "0")));

        // An operation is at DONE exactly when it is CONFIRMED, in a known class, at known steps.
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("1", "op-1", "'CONFIRMED'", "'LEDGER_POST'", "'LEDGER_POST'")));
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("1", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'DONE'")));
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("1", "op-1", "'SOMETHING'", "'LEDGER_POST'", "'LEDGER_POST'")));
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("1", "op-1", "'UNDISPATCHED'", "'NOWHERE'", "'LEDGER_POST'")));
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("1", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'NOWHERE'")));
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("1", "op-1", "NULL", "'LEDGER_POST'", "'LEDGER_POST'")));
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(INCIDENT, operation("0", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'LEDGER_POST'")));
        // The columns of an operation belong to an operation: a pass that holds one is refused.
        assertRejected(
                APP,
                "incident_evidence_operation",
                List.of(
                        INCIDENT,
                        pass2("1", "0", "0", "0", EMPTY_DIGEST, "0", "0")
                                .replace("pass_examined)", "pass_examined, op_class)")
                                .replace(", 0, 0)", ", 0, 0, 'CONFIRMED')")));
        // An operation is stated once for a pass, whatever key it is kept under.
        assertRejected(
                APP,
                "incident_evidence_operation_once",
                List.of(
                        INCIDENT,
                        operation("1", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'LEDGER_POST'"),
                        operation("1", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'LEDGER_POST'")
                                .replace("'operation/1/op-1'", "'operation/1/op-1/again'")));
        assertAccepted(
                APP,
                List.of(
                        INCIDENT,
                        operation("1", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'LEDGER_POST'"),
                        operation("2", "op-1", "'UNDISPATCHED'", "'LEDGER_POST'", "'LEDGER_POST'")));
    }

    @Test
    void anItemTypeThatNoCheckKnowsIsRefusedAndARunStatesItsPendingOperationsWholeOrNotAtAll() {
        assertRejected(
                APP,
                "violates check constraint",
                List.of(INCIDENT, review("e-1", 5).replace("'ESCALATION_REVIEW'", "'REASSERTION_OTHER'")));
        // A run/3 reads a bounded number of pending operations, and none is the digest of nothing.
        assertAccepted(APP, ticketed(run3("0", EMPTY_DIGEST)));
        assertAccepted(APP, ticketed(run3("2", SOME_DIGEST)));
        assertRejected(APP, "incident_evidence_run_pending", ticketed(run3("0", SOME_DIGEST)));
        assertRejected(APP, "incident_evidence_run_pending", ticketed(run3("100001", SOME_DIGEST)));
        assertRejected(APP, "incident_evidence_run_pending", ticketed(run3("-1", SOME_DIGEST)));
        assertRejected(APP, "incident_evidence_run_pending", ticketed(run3("1", "'XYZ'")));
        assertRejected(APP, "incident_evidence_run_pending", ticketed(run3("NULL", SOME_DIGEST)));
        assertRejected(APP, "incident_evidence_run_pending", ticketed(run3("1", "NULL")));
        // A row that is no run states none.
        assertRejected(
                APP,
                "incident_evidence_run_pending",
                List.of(
                        INCIDENT,
                        review("e-1", 5)
                                .replace(
                                        "review_disposition)",
                                        "review_disposition, run_pending_count, run_pending_digest)")
                                .replace("'ACCEPTED')", "'ACCEPTED', 0, " + EMPTY_DIGEST + ")")));
        // The rows stay append only for the runtime role and the owner, whatever they hold.
        List<String> kept = List.of(INCIDENT, pass2("1", "0", "0", "0", EMPTY_DIGEST, "0", "0"));
        for (String change : List.of(
                "UPDATE incident_evidence SET pass_examined = 0 WHERE item_type = 'REASSERTION_PASS'",
                "DELETE FROM incident_evidence WHERE item_type = 'REASSERTION_PASS'")) {
            assertRejected(APP, "permission denied", statements(kept, change));
            assertRejected(OWNER, "append-only", statements(kept, change));
        }
    }
}
