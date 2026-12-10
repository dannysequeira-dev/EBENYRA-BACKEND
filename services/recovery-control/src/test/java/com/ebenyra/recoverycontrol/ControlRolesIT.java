package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The database roles of the control plane, tested with the real roles of the control cluster: the owner that migrates,
 * the runtime role, the backup role that pg_dump uses and the read-only operations role. The control plane has no
 * separate gate role: its state moves in the same transaction as the log entry and the evidence of the command, so no
 * second pool can hold that right (V13). What stops the runtime role from rewriting that state is the column grants
 * and the triggers that {@link ControlDatabaseIT} tests.
 *
 * <p>Not covered: a role that already has the rights, a superuser, and a process that holds more than one credential
 * (threat model of docs/operations/disaster-recovery.md).
 */
class ControlRolesIT {

    private static final String DUMP = "/tmp/db_recovery_control.roles.dump";

    private static final String SECURITY_DEFINER_FUNCTIONS =
            "SELECT n.nspname || '.' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')'"
                    + " FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                    + " WHERE p.prosecdef AND n.nspname NOT IN ('pg_catalog', 'information_schema')"
                    + " AND n.nspname !~ '^pg_' ORDER BY 1";

    @BeforeAll
    static void migrate() {
        ControlCluster.start("sandbox", "", "").close();
    }

    private static List<String> query(String role, String database, String sql) throws SQLException {
        try (Connection connection = ControlCluster.connect(database, role);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            while (result.next()) {
                rows.add(result.getString(1));
            }
            return rows;
        }
    }

    private static String owned(String sql) throws SQLException {
        return query("control_owner", ControlCluster.DEFAULT_DATABASE, sql).getFirst();
    }

    /** Rolled back, so that nothing here changes the database. */
    private static void run(String role, String... statements) throws SQLException {
        try (Connection connection = ControlCluster.connect(role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                if (role.equals("control_ro")) {
                    // The read-only role starts transactions read-only; these tests examine its rights.
                    statement.execute("SET TRANSACTION READ WRITE");
                }
                for (String sql : statements) {
                    statement.execute(sql);
                }
            } finally {
                connection.rollback();
            }
        }
    }

    private static void assertDenied(String role, String message, String... statements) {
        assertThatThrownBy(() -> run(role, statements))
                .as("%s: %s", role, String.join("; ", statements))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    @Test
    void everyRoleIsAnOrdinaryLoginRoleAndOnlyTheOwnerOwns() throws SQLException {
        for (String kind : List.of("owner", "app", "backup", "ro")) {
            String role = "control_" + kind;
            assertThat(owned("SELECT rolcanlogin || '|' || rolsuper || '|' || rolcreaterole || '|' || rolcreatedb"
                            + " || '|' || rolreplication || '|' || rolbypassrls FROM pg_roles WHERE rolname = '" + role
                            + "'"))
                    .as(role)
                    .isEqualTo("true|false|false|false|false|false");
            if (!kind.equals("owner")) {
                assertThat(owned("SELECT pg_has_role('" + role + "', 'control_owner', 'MEMBER')"))
                        .as("%s is not a member of the owner", role)
                        .isEqualTo("f");
            }
        }
        // On purpose: see V13.
        assertThat(owned("SELECT count(*) FROM pg_roles WHERE rolname = 'control_gate'"))
                .isEqualTo("0");
    }

    @Test
    void theBackupAndReadOnlyRolesReadEveryTableAndWriteNone() throws SQLException {
        List<String> tables = query(
                "control_owner",
                ControlCluster.DEFAULT_DATABASE,
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename");
        assertThat(tables).contains("control_log", "control_head", "flyway_schema_history", "approval");
        for (String kind : List.of("backup", "ro")) {
            String role = "control_" + kind;
            for (String table : tables) {
                assertThat(owned("SELECT has_table_privilege('" + role + "', '" + table + "', 'SELECT')"))
                        .as("%s reads %s", role, table)
                        .isEqualTo("t");
                assertThat(owned("SELECT has_table_privilege('" + role + "', '" + table
                                + "', 'INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')"))
                        .as("%s writes %s", role, table)
                        .isEqualTo("f");
                assertThat(owned("SELECT has_any_column_privilege('" + role + "', '" + table
                                + "', 'INSERT,UPDATE,REFERENCES')"))
                        .as("%s writes a column of %s", role, table)
                        .isEqualTo("f");
            }
            assertThat(query(role, ControlCluster.DEFAULT_DATABASE, "SELECT count(*) >= 0 FROM control_head"))
                    .containsExactly("t");
            assertDenied(role, "permission denied", "DELETE FROM control_log");
            assertDenied(role, "permission denied", "TRUNCATE control_log");
            assertDenied(role, "permission denied", "UPDATE control_head SET epoch = epoch");
            assertDenied(
                    role,
                    "permission denied",
                    "INSERT INTO control_log (kind, body, actor) VALUES ('TEST', 'x'::bytea, 'test')");
            assertDenied(role, "must be owner", "ALTER TABLE control_log DISABLE TRIGGER ALL");
            assertDenied(role, "permission denied", "CREATE TEMPORARY TABLE injected (x int)");
            assertDenied(role, "permission denied", "CREATE TABLE injected (x int)");
            assertDenied(role, "permission denied", "SET session_replication_role = replica");
        }
        for (String sequence : query(
                "control_owner",
                ControlCluster.DEFAULT_DATABASE,
                "SELECT sequencename FROM pg_sequences WHERE schemaname = 'public'")) {
            assertThat(owned("SELECT has_sequence_privilege('control_backup', '" + sequence + "', 'SELECT')"))
                    .as("the backup role reads %s", sequence)
                    .isEqualTo("t");
            assertThat(owned("SELECT has_sequence_privilege('control_backup', '" + sequence + "', 'USAGE,UPDATE')"))
                    .as("the backup role advances %s", sequence)
                    .isEqualTo("f");
            assertThat(owned("SELECT has_sequence_privilege('control_ro', '" + sequence + "', 'USAGE,UPDATE')"))
                    .isEqualTo("f");
        }
    }

    @Test
    void theReadOnlyRoleIsReadOnlyByDefaultAndByItsRights() throws SQLException {
        assertThat(query("control_ro", ControlCluster.DEFAULT_DATABASE, "SHOW default_transaction_read_only"))
                .containsExactly("on");
        assertThatThrownBy(() -> {
                    try (Connection connection = ControlCluster.connect("control_ro");
                            Statement statement = connection.createStatement()) {
                        statement.execute("DELETE FROM control_log");
                    }
                })
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("read-only transaction");
        // With the default reset, the missing right still refuses.
        assertDenied(
                "control_ro",
                "permission denied",
                "SET default_transaction_read_only = off",
                "DELETE FROM control_log");
    }

    @Test
    void aTableThatTheOwnerCreatesLaterIsReadableByTheBackupAndReadOnlyRolesAndNotWritableByAnyone()
            throws SQLException {
        try (Connection owner = ControlCluster.connect("control_owner");
                Statement statement = owner.createStatement()) {
            owner.setAutoCommit(false);
            try {
                statement.execute("CREATE TABLE later_table (x int)");
                for (String kind : List.of("backup", "ro")) {
                    assertThat(scalar(
                                    statement,
                                    "SELECT has_table_privilege('control_" + kind + "', 'later_table', 'SELECT')"))
                            .isEqualTo("t");
                    assertThat(scalar(
                                    statement,
                                    "SELECT has_table_privilege('control_" + kind
                                            + "', 'later_table', 'INSERT,UPDATE,DELETE,TRUNCATE')"))
                            .isEqualTo("f");
                }
                assertThat(
                                scalar(
                                        statement,
                                        "SELECT has_table_privilege('control_app', 'later_table', 'SELECT,INSERT,UPDATE,DELETE')"))
                        .isEqualTo("f");
            } finally {
                owner.rollback();
            }
        }
    }

    private static String scalar(Statement statement, String sql) throws SQLException {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    /**
     * The owner decision: SECURITY DEFINER is not a general pattern. V9 had one function with it and V11 removed it;
     * the list of justified exceptions is empty, and an entry would need a pinned search path, no EXECUTE for PUBLIC
     * and a test of its own.
     */
    @Test
    void noFunctionOfTheControlDatabaseRunsWithTheRightsOfItsOwner() throws SQLException {
        assertThat(query("control_owner", ControlCluster.DEFAULT_DATABASE, SECURITY_DEFINER_FUNCTIONS))
                .isEmpty();
        try (Connection owner = ControlCluster.connect("control_owner");
                Statement statement = owner.createStatement()) {
            owner.setAutoCommit(false);
            try {
                // The check is not vacuous: it finds one.
                statement.execute(
                        "CREATE FUNCTION probe_definer() RETURNS int LANGUAGE sql SECURITY DEFINER AS 'SELECT 1'");
                try (ResultSet result = statement.executeQuery(SECURITY_DEFINER_FUNCTIONS)) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getString(1)).isEqualTo("public.probe_definer()");
                }
            } finally {
                owner.rollback();
            }
        }
    }

    /**
     * A dump by the backup role restores completely. The control cluster provisions no restore role, so the restore is
     * made by its administrator, a superuser. The dump itself needs none.
     */
    @Test
    void aDumpByTheBackupRoleRestoresIntoAScratchDatabase() throws SQLException {
        String scratch = "db_roles_scratch";
        try (Connection administrator = ControlCluster.connect("postgres", "control_admin");
                Statement statement = administrator.createStatement()) {
            try {
                statement.execute("COPY (SELECT 1) TO PROGRAM 'pg_dump -U control_backup --format=custom --file=" + DUMP
                        + " db_recovery_control'");
                statement.execute("DROP DATABASE IF EXISTS " + scratch + " WITH (FORCE)");
                statement.execute("CREATE DATABASE " + scratch + " OWNER control_owner");
                statement.execute("COPY (SELECT 1) TO PROGRAM 'pg_restore -U control_admin --exit-on-error --dbname="
                        + scratch + " " + DUMP + "'");
                String facts = "SELECT (SELECT count(*) FROM pg_tables WHERE schemaname = 'public') || '|'"
                        + " || (SELECT max(version::int) FROM flyway_schema_history WHERE success) || '|'"
                        + " || (SELECT count(*) FROM control_head)";
                assertThat(query("control_backup", scratch, facts))
                        .isEqualTo(query("control_backup", ControlCluster.DEFAULT_DATABASE, facts));
                assertThat(query(
                                "control_owner",
                                scratch,
                                "SELECT has_table_privilege('control_app', 'control_log', 'UPDATE')"))
                        .containsExactly("f");
            } finally {
                statement.execute("DROP DATABASE IF EXISTS " + scratch + " WITH (FORCE)");
                statement.execute("COPY (SELECT 1) TO PROGRAM 'rm -f " + DUMP + "'");
            }
        }
    }
}
