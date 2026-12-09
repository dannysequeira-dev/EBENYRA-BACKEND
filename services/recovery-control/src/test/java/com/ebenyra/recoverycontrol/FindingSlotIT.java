package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Review finding L7 (migration V11): the findings of a committed run are final, by slots and an invoker-rights trigger,
 * without a SECURITY DEFINER function and without the system column xmin. Everything is done as the runtime role, on a
 * database of its own, and every test uses an incident of its own.
 */
class FindingSlotIT {

    private static final String DATABASE = "db_it_finding_slots";
    private static final String APP = "control_app";
    private static final String OWNER = "control_owner";

    @BeforeAll
    static void migrate() {
        ControlCluster.fresh(DATABASE);
        ControlCluster.start(RecoveryControlApplication.builder(), DATABASE, "sandbox", "", "")
                .close();
    }

    private static Connection connect(String role) throws SQLException {
        return ControlCluster.connect(DATABASE, role);
    }

    private static String incident(int n) {
        return "'00000000-0000-4000-8000-" + String.format("%012d", n) + "'";
    }

    /** The incident and its ticket, committed, as the control plane leaves them before a run is kept. */
    private static void incidentWithTicket(int n) throws SQLException {
        committed(
                APP,
                "INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by) VALUES (" + incident(n) + ", "
                        + (1000 + n) + ", 'test', 'test')",
                "INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq) VALUES (" + incident(n)
                        + ", 's', 1, 1)");
    }

    /** A run/2 row as the control plane writes it: {@code findings} of them, all of them discrepancies. */
    private static String run(int n, String key, int findings) {
        String status = findings == 0 ? "'PASSED'" : "'DISCREPANCIES'";
        return "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type, body_bytes,"
                + " statement_epoch, statement_version, run_scope, run_status, run_sequence, unexamined, discrepant,"
                + " orphans, finding_count, run_id, run_digest, run_checkpoint, consistent, in_flight, uncertain,"
                + " inconclusive) VALUES (" + incident(n) + ", 'RUN', 's/" + key
                + "', repeat('0', 64), 'x'::bytea, 1, 'RUN', 1, 1, 2, 's', " + status + ", 1, 0, " + findings + ", 0, "
                + findings + ", '" + key + "', repeat('0', 64), 0, 0, 0, 0, 0)";
    }

    private static String finding(int n, String key, int ordinal) {
        return "INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal, ordinal) VALUES ("
                + incident(n) + ", 's/" + key + "', 'f-" + key + "-" + ordinal + "', 'KIND', '-', " + ordinal + ")";
    }

    /** Another finding, with an identifier of its own, for a slot that may be taken already. */
    private static String another(int n, String key, int ordinal) {
        return "INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal, ordinal) VALUES ("
                + incident(n) + ", 's/" + key + "', 'other-" + ordinal + "', 'KIND', '-', " + ordinal + ")";
    }

    /** A committed run with this many findings, each in the slot of its number. */
    private static void committedRun(int n, String key, int findings) throws SQLException {
        String[] statements = new String[findings + 1];
        statements[0] = run(n, key, findings);
        for (int slot = 1; slot <= findings; slot++) {
            statements[slot] = finding(n, key, slot);
        }
        committed(APP, statements);
    }

    private static void committed(String role, String... statements) throws SQLException {
        try (Connection connection = connect(role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    statement.execute(sql);
                }
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    private static String value(String role, String sql) throws SQLException {
        try (Connection connection = connect(role);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            Object found = rows.getObject(1);
            return found instanceof Boolean flag ? (flag ? "t" : "f") : found == null ? null : found.toString();
        }
    }

    /** Runs one statement in a transaction of its own as the runtime role and returns the SQLState of its refusal. */
    private static String refusedWith(String sql) {
        try (Connection connection = connect(APP);
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            try {
                statement.execute(sql);
                return "accepted";
            } finally {
                connection.rollback();
            }
        } catch (SQLException refused) {
            return refused.getSQLState() + " " + refused.getMessage();
        }
    }

    @Test
    void aFindingForACommittedRunIsRefusedWhateverItsSlot() throws SQLException {
        incidentWithTicket(1);
        committedRun(1, "r1", 2);
        assertThat(value(APP, "SELECT count(*) FROM run_finding WHERE incident_id = " + incident(1)))
                .isEqualTo("2");

        // One slot above the findings that the run states, and a slot far above it.
        assertThat(refusedWith(finding(1, "r1", 3))).startsWith("RF003").contains("has no slot 3");
        assertThat(refusedWith(finding(1, "r1", 1000))).startsWith("RF003");
        // The slots that the run states are taken, whatever the finding that asks for them.
        assertThat(refusedWith(another(1, "r1", 1))).startsWith("23505").contains("run_finding_slot");
        assertThat(refusedWith(another(1, "r1", 2))).startsWith("23505").contains("run_finding_slot");
        // The same finding again is refused as well, by its identifier.
        assertThat(refusedWith(finding(1, "r1", 1))).startsWith("23505");
        // A slot below one is not a slot. The trigger answers first; the CHECK constraint of the column is its
        // backstop.
        assertThat(refusedWith(finding(1, "r1", 0))).startsWith("RF003").contains("has no slot 0");
        assertThat(refusedWith(finding(1, "r1", -1))).startsWith("RF003");
        assertThat(value(APP, "SELECT count(*) FROM run_finding WHERE incident_id = " + incident(1)))
                .isEqualTo("2");
    }

    @Test
    void aRunThatStatesNoFindingTakesNone() throws SQLException {
        incidentWithTicket(2);
        committedRun(2, "clean", 0);
        assertThat(refusedWith(finding(2, "clean", 1))).startsWith("RF003").contains("states 0 findings");
        // Not in the transaction of the run either: the run states none.
        incidentWithTicket(10);
        assertThat(refusedWith(run(10, "z", 0) + "; " + finding(10, "z", 1))).startsWith("RF003");
    }

    @Test
    void aFindingForARunThatDoesNotExistIsRefused() throws SQLException {
        incidentWithTicket(3);
        assertThat(refusedWith(finding(3, "ghost", 1))).startsWith("RF001").contains("not visible");
    }

    @Test
    void aFindingForALegacyRunIsRefused() throws SQLException {
        incidentWithTicket(4);
        // A run/1 can no longer be kept through the runtime role. A database that was migrated holds one, which the
        // owner
        // writes here with the guard lifted for the statement.
        committed(
                OWNER,
                "ALTER TABLE incident_evidence DISABLE TRIGGER incident_evidence_run_ticket",
                "INSERT INTO incident_evidence (incident_id, kind, item_key, digest, body, log_seq, item_type, body_bytes,"
                        + " statement_epoch, statement_version, run_scope, run_status, finding_count, run_id,"
                        + " run_digest, run_checkpoint) VALUES (" + incident(4)
                        + ", 'RUN', 's/legacy', repeat('0', 64), 'x'::bytea, 1, 'RUN', 1, 1, 1, 's', 'FAILED', 1,"
                        + " 'legacy', repeat('0', 64), 0)",
                "ALTER TABLE incident_evidence ENABLE TRIGGER incident_evidence_run_ticket");
        assertThat(refusedWith(finding(4, "legacy", 1))).startsWith("RF002").contains("no findings under a slot");
    }

    @Test
    void aRunThreeIsStoredAsVersionTwoAndTakesItsFindingsLikeARunTwo() throws SQLException {
        incidentWithTicket(5);
        // The pending columns of a run/3 are set; the version of its row stays 2.
        String runThree = run(5, "r3", 2)
                .replace("inconclusive)", "inconclusive, run_pending_count, run_pending_digest)")
                .replaceFirst("0, 0, 0, 0, 0\\)$", "0, 0, 0, 0, 0, 1, repeat('a', 64))");
        committed(APP, runThree, finding(5, "r3", 1), finding(5, "r3", 2));
        assertThat(value(
                        APP,
                        "SELECT statement_version || ' ' || run_pending_count FROM incident_evidence"
                                + " WHERE incident_id = " + incident(5)))
                .isEqualTo("2 1");
        assertThat(refusedWith(finding(5, "r3", 3))).startsWith("RF003");
        assertThat(refusedWith(another(5, "r3", 2))).startsWith("23505").contains("run_finding_slot");
    }

    @Test
    void aRunNeedsExactlyTheSlotsThatItStatesWhenItCommits() throws SQLException {
        incidentWithTicket(6);
        // A slot missing: the deferred check of V7 refuses at commit.
        assertThatThrownBy(() -> committed(APP, run(6, "short", 2), finding(6, "short", 1)))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("findings are not all recorded");
        // The same finding twice in one transaction is the same slot.
        assertThat(refusedWith(run(6, "twice", 2) + "; " + finding(6, "twice", 1) + "; " + another(6, "twice", 1)))
                .startsWith("23505")
                .contains("run_finding_slot");
        assertThat(value(APP, "SELECT count(*) FROM incident_evidence WHERE incident_id = " + incident(6)))
                .isEqualTo("0");
    }

    @Test
    void aRunThatAnotherTransactionIsStillWritingTakesNoFindingFromAnyoneElse() throws Exception {
        incidentWithTicket(7);
        try (Connection writer = connect(APP);
                Statement writing = writer.createStatement();
                Connection other = connect(APP);
                Statement trying = other.createStatement()) {
            writer.setAutoCommit(false);
            writing.execute(run(7, "open", 1));
            // The run is not committed: another transaction does not see it, and its finding is refused at once, not
            // after the run commits and not with a wait.
            other.setAutoCommit(false);
            trying.execute("SET LOCAL lock_timeout = '2s'");
            long started = System.nanoTime();
            assertThatThrownBy(() -> trying.execute(finding(7, "open", 1)))
                    .isInstanceOfSatisfying(
                            SQLException.class,
                            refused -> assertThat(refused.getSQLState()).isEqualTo("RF001"));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            other.rollback();

            // The writer states the finding and commits; the run is then final.
            writing.execute(finding(7, "open", 1));
            writer.commit();
        }
        assertThat(refusedWith(another(7, "open", 1))).startsWith("23505").contains("run_finding_slot");
        assertThat(refusedWith(finding(7, "open", 2))).startsWith("RF003");
    }

    @Test
    void twoTransactionsThatKeepTheSameRunWaitForEachOtherAndTheSecondIsRefusedAfterTheCommit() throws Exception {
        incidentWithTicket(8);
        try (Connection first = connect(APP);
                Statement firstStatement = first.createStatement();
                Connection second = connect(APP);
                Statement secondStatement = second.createStatement()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            firstStatement.execute(run(8, "same", 1));
            firstStatement.execute(finding(8, "same", 1));
            // The second names the same run: its row waits for the first, because the key of a statement is unique.
            CompletableFuture<String> answer = CompletableFuture.supplyAsync(() -> {
                try {
                    secondStatement.execute(run(8, "same", 1));
                    return "accepted";
                } catch (SQLException refused) {
                    return refused.getSQLState();
                }
            });
            awaitLockWait(answer);
            assertThat(answer.isDone()).as("the second waits for the first").isFalse();
            first.commit();
            assertThat(answer.get(10, TimeUnit.SECONDS)).isEqualTo("23505");
            second.rollback();
        }
        assertThat(value(APP, "SELECT count(*) FROM run_finding WHERE incident_id = " + incident(8)))
                .isEqualTo("1");
    }

    /** Waits until some session of the database waits for a lock. */
    private static void awaitLockWait(CompletableFuture<String> answer) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            assertThat(answer.isDone())
                    .as("the second answered at once: %s", answer.getNow("pending"))
                    .isFalse();
            // As the runtime role, whose sessions these are: another role does not see the wait of a session.
            if (!"0"
                    .equals(value(
                            APP,
                            "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()"
                                    + " AND wait_event_type = 'Lock'"))) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("no session waited for a lock within 10 seconds; sessions: "
                + value(
                        APP,
                        "SELECT string_agg(concat_ws(' ', pid, state, wait_event_type, wait_event), '; ')"
                                + " FROM pg_stat_activity WHERE datname = current_database()"));
    }

    @Test
    void aSavepointThatIsReleasedKeepsTheFindingsAndOneThatIsRolledBackDoesNot() throws SQLException {
        incidentWithTicket(9);
        incidentWithTicket(11);
        incidentWithTicket(12);
        // Released: the findings are the transaction's, and the run commits with them.
        committed(
                APP,
                run(9, "kept", 2),
                "SAVEPOINT slot",
                finding(9, "kept", 1),
                "RELEASE SAVEPOINT slot",
                finding(9, "kept", 2));
        assertThat(value(APP, "SELECT count(*) FROM run_finding WHERE incident_id = " + incident(9)))
                .isEqualTo("2");

        // The run itself rolled back with the savepoint: a finding for it is refused as for a run that does not exist.
        assertThat(refusedWith("SAVEPOINT slot; " + run(11, "gone", 1) + "; ROLLBACK TO SAVEPOINT slot; "
                        + finding(11, "gone", 1)))
                .startsWith("RF001");

        // The finding rolled back with the savepoint: the run states one and none is recorded, so the commit is
        // refused.
        assertThatThrownBy(() -> committed(
                        APP,
                        run(12, "lost", 1),
                        "SAVEPOINT slot",
                        finding(12, "lost", 1),
                        "ROLLBACK TO SAVEPOINT slot"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("findings are not all recorded");
    }

    @Test
    void theRuntimeRoleHoldsNoPrivilegeThatCouldRewriteTheFindingsOrTheRows() throws SQLException {
        // Tables.
        for (String privilege : List.of("UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
            assertThat(value(
                            APP,
                            "SELECT has_table_privilege('control_app', 'public.run_finding', '" + privilege + "')"))
                    .as("run_finding %s", privilege)
                    .isEqualTo("f");
        }
        assertThat(value(APP, "SELECT has_table_privilege('control_app', 'public.run_finding', 'INSERT')"))
                .isEqualTo("t");
        for (String privilege : List.of("DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
            assertThat(value(
                            APP,
                            "SELECT has_table_privilege('control_app', 'public.incident_evidence', '" + privilege
                                    + "')"))
                    .as("incident_evidence %s", privilege)
                    .isEqualTo("f");
        }
        // No column of the evidence or of the findings can be updated.
        for (String table : List.of("incident_evidence", "run_finding")) {
            assertThat(value(
                            APP,
                            "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public'"
                                    + " AND table_name = '" + table
                                    + "' AND has_column_privilege('control_app', 'public."
                                    + table + "', column_name, 'UPDATE')"))
                    .as("updatable columns of %s", table)
                    .isEqualTo("0");
            assertThat(value(APP, "SELECT has_table_privilege('control_app', 'public." + table + "', 'UPDATE')"))
                    .isEqualTo("f");
        }
        // The schema and the database.
        assertThat(value(APP, "SELECT has_schema_privilege('control_app', 'public', 'CREATE')"))
                .isEqualTo("f");
        assertThat(value(APP, "SELECT has_schema_privilege('control_app', 'public', 'USAGE')"))
                .isEqualTo("t");
        assertThat(value(APP, "SELECT has_database_privilege('control_app', current_database(), 'TEMPORARY')"))
                .isEqualTo("f");
        assertThat(value(APP, "SELECT has_database_privilege('control_app', current_database(), 'CREATE')"))
                .isEqualTo("f");
        assertThat(value(APP, "SELECT has_database_privilege('control_app', current_database(), 'CONNECT')"))
                .isEqualTo("t");

        // What the role cannot do with SQL.
        assertThat(refusedWith("SET session_replication_role = replica")).startsWith("42501");
        assertThat(refusedWith("SET LOCAL session_replication_role = replica")).startsWith("42501");
        assertThat(refusedWith("ALTER TABLE run_finding DISABLE TRIGGER run_finding_slot"))
                .startsWith("42501");
        assertThat(refusedWith("ALTER TABLE run_finding DISABLE TRIGGER ALL")).startsWith("42501");
        assertThat(refusedWith("ALTER TABLE incident_evidence DISABLE TRIGGER USER"))
                .startsWith("42501");
        assertThat(refusedWith("DROP TRIGGER run_finding_slot ON run_finding")).startsWith("42501");
        assertThat(refusedWith("CREATE TEMPORARY TABLE shadow (x int)")).startsWith("42501");
        assertThat(refusedWith("CREATE TABLE public.shadow (x int)")).startsWith("42501");
        assertThat(refusedWith("CREATE FUNCTION public.evil() RETURNS int LANGUAGE sql AS 'SELECT 1'"))
                .startsWith("42501");
        assertThat(refusedWith("UPDATE run_finding SET ordinal = 9")).startsWith("42501");
        assertThat(refusedWith("DELETE FROM run_finding")).startsWith("42501");
        assertThat(refusedWith("TRUNCATE run_finding")).startsWith("42501");
        assertThat(refusedWith("UPDATE incident_evidence SET run_status = 'PASSED'"))
                .startsWith("42501");
        // The role is not a member of the owner, and is no superuser.
        assertThat(value(APP, "SELECT pg_has_role('control_app', 'control_owner', 'MEMBER')"))
                .isEqualTo("f");
        assertThat(value(
                        APP,
                        "SELECT rolsuper OR rolcreaterole OR rolcreatedb OR rolbypassrls FROM pg_roles"
                                + " WHERE rolname = 'control_app'"))
                .isEqualTo("f");
    }

    @Test
    void noFunctionOfTheSchemaRunsWithTheRightsOfItsOwnerAndTheSlotGuardHasInvokerRights() throws SQLException {
        assertThat(value(
                        OWNER,
                        "SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                                + " WHERE n.nspname = 'public' AND p.prosecdef"))
                .isEqualTo("0");
        assertThat(value(
                        OWNER,
                        "SELECT string_agg(p.proname, ',') FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                                + " WHERE n.nspname = 'public' AND p.proname IN ('guard_run_finding_slot')"))
                .isEqualTo("guard_run_finding_slot");
        assertThat(value(OWNER, "SELECT count(*) FROM pg_proc WHERE proname = 'guard_run_finding_insert'"))
                .isEqualTo("0");
        assertThat(value(OWNER, "SELECT proconfig::text FROM pg_proc WHERE proname = 'guard_run_finding_slot'"))
                .isEqualTo("{\"search_path=pg_catalog, pg_temp\"}");
        // The function names no system column, and its text does not use the transaction identifier.
        assertThat(value(
                        OWNER,
                        "SELECT prosrc ~* '(xmin|xmax|pg_current_xact_id|txid)' FROM pg_proc"
                                + " WHERE proname = 'guard_run_finding_slot'"))
                .isEqualTo("f");
        // Nobody calls it: only the trigger does, and firing a trigger needs no right to execute its function.
        assertThat(value(
                        APP,
                        "SELECT has_function_privilege('control_app', 'public.guard_run_finding_slot()', 'EXECUTE')"))
                .isEqualTo("f");
        assertThat(refusedWith("SELECT public.guard_run_finding_slot()")).startsWith("42501");
        // A function that the owner adds from now on is not executable by PUBLIC either.
        assertThat(value(
                        OWNER,
                        "SELECT count(*) FROM pg_default_acl d WHERE d.defaclrole = 'control_owner'::regrole"
                                + " AND d.defaclobjtype = 'f'"))
                .isEqualTo("1");
        try (Connection connection = connect(OWNER);
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            try {
                statement.execute("CREATE FUNCTION public.probe() RETURNS int LANGUAGE sql AS 'SELECT 1'");
                try (ResultSet rows = statement.executeQuery(
                        "SELECT has_function_privilege('control_app', 'public.probe()', 'EXECUTE')")) {
                    rows.next();
                    assertThat(rows.getString(1)).isEqualTo("f");
                }
            } finally {
                connection.rollback();
            }
        }
    }
}
