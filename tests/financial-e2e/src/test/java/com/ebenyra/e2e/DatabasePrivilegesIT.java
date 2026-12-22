package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.recoveryadmission.GateDatabase;
import com.ebenyra.infrastructure.recoveryadmission.GateDatabaseProperties;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * What each database role of the four financial services may and may not do, tested with the real roles that
 * deploy/postgres/init-service-dbs.sh creates and the grants of the migrations, never with a mock.
 *
 * <p>What this proves is the separation of duties between the roles: the runtime role cannot move the recovery
 * gate, the gate role touches nothing but the gate, the backup and read-only roles write nothing, and no function
 * runs with the rights of its owner. It proves nothing against a role that already has the rights, a superuser, or
 * a process that holds the credential of more than one role (see the threat model of
 * docs/operations/disaster-recovery.md).
 */
class DatabasePrivilegesIT {

    private static final List<String> SERVICES = List.of("wallet", "ledger", "transactions", "reconciliation");

    /** A table that the runtime role of each service writes. */
    private static final Map<String, String> MONEY_TABLE = Map.of(
            "wallet", "wallet_account",
            "ledger", "journal",
            "transactions", "money_operation",
            "reconciliation", "reconciliation_run");

    private static final List<String> GATE_COLUMNS =
            List.of("epoch", "phase", "authorization_digest", "control_head", "changed_at");

    /**
     * Functions that may run with the rights of their owner, each with the reason. The owner decision is that
     * SECURITY DEFINER is not a general pattern: the list is empty, and an entry needs a pinned search path, no
     * EXECUTE for PUBLIC and a test of its own.
     */
    private static final Map<String, String> JUSTIFIED_SECURITY_DEFINER = Map.of();

    private static final String SECURITY_DEFINER_FUNCTIONS =
            "SELECT n.nspname || '.' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')'"
                    + " FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                    + " WHERE p.prosecdef AND n.nspname NOT IN ('pg_catalog', 'information_schema')"
                    + " AND n.nspname !~ '^pg_' ORDER BY 1";

    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;

    @BeforeAll
    static void startServices() throws IOException {
        // Starting the services runs the migrations and starts every coordinator through the gate role.
        kernel = new Kernel();
        reconciliation = kernel.startReconciliation();
    }

    @AfterAll
    static void stopServices() {
        reconciliation.close();
        kernel.close();
    }

    // ---- Helpers ----

    private static List<String> query(String service, String role, String sql) throws SQLException {
        try (Connection connection = Kernel.connect(service, role);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            while (result.next()) {
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                    columns.add(result.getString(i));
                }
                rows.add(String.join("|", columns));
            }
            return rows;
        }
    }

    /** The statements run in one transaction that is rolled back, so that nothing here changes a database. */
    private static void run(String service, String role, String... statements) throws SQLException {
        try (Connection connection = Kernel.connect(service, role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                if (role.endsWith("_ro")) {
                    // The read-only role starts every transaction read-only, which would refuse a write before its
                    // rights are asked. What these tests examine is the rights, so the transaction asks for writing.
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

    private static void assertDenied(String service, String role, String message, String... statements) {
        assertThatThrownBy(() -> run(service, role, statements))
                .as("%s as %s: %s", service, role, String.join("; ", statements))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    private static boolean privilege(String service, String sql) {
        return Databases.value(service, sql).equals("t");
    }

    private static List<String> tables(String service) {
        return Databases.rows(
                service, "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename");
    }

    private static List<String> sequences(String service) {
        return Databases.rows(
                service, "SELECT sequencename FROM pg_sequences WHERE schemaname = 'public' ORDER BY sequencename");
    }

    private static final String GATE_INSERT =
            "INSERT INTO recovery_gate_event (epoch, phase, authorization_digest, control_head)"
                    + " SELECT epoch, phase, authorization_digest, control_head FROM recovery_gate";

    // ---- The roles themselves ----

    @Test
    void everyRoleIsAnOrdinaryLoginRoleAndNoRuntimeRoleIsAMemberOfTheOwner() {
        for (String service : SERVICES) {
            for (String kind : List.of("owner", "app", "gate", "backup", "ro")) {
                String role = service + "_" + kind;
                assertThat(Databases.value(
                                service,
                                "SELECT rolcanlogin || '|' || rolsuper || '|' || rolcreaterole || '|' || rolcreatedb"
                                        + " || '|' || rolreplication || '|' || rolbypassrls FROM pg_roles"
                                        + " WHERE rolname = '" + role + "'"))
                        .as(role)
                        .isEqualTo("true|false|false|false|false|false");
                if (!kind.equals("owner")) {
                    assertThat(privilege(
                                    service, "SELECT pg_has_role('" + role + "', '" + service + "_owner', 'MEMBER')"))
                            .as("%s is not a member of its owner", role)
                            .isFalse();
                }
            }
        }
    }

    @Test
    void theRestoreRoleCreatesDatabasesAndMayOnlyBecomeAnOwnerWithoutInheritingFromIt() {
        assertThat(Databases.value(
                        "wallet",
                        "SELECT rolcanlogin || '|' || rolsuper || '|' || rolcreaterole || '|' || rolcreatedb"
                                + " || '|' || rolreplication || '|' || rolbypassrls FROM pg_roles"
                                + " WHERE rolname = 'dr_restore'"))
                .isEqualTo("true|false|false|true|false|false");
        for (String service : SERVICES) {
            assertThat(Databases.value(
                            service,
                            "SELECT m.inherit_option || '|' || m.set_option FROM pg_auth_members m"
                                    + " JOIN pg_roles owner ON owner.oid = m.roleid"
                                    + " JOIN pg_roles member ON member.oid = m.member"
                                    + " WHERE owner.rolname = '" + service
                                    + "_owner' AND member.rolname = 'dr_restore'"))
                    .as("membership of dr_restore in %s_owner (inherit|set)", service)
                    .isEqualTo("false|true");
            assertThat(privilege(
                            service, "SELECT has_database_privilege('dr_restore', 'db_" + service + "', 'CONNECT')"))
                    .as("dr_restore cannot connect to the live db_%s", service)
                    .isFalse();
        }
    }

    @Test
    void noRoleOfAServiceCanConnectToAnotherServiceDatabase() {
        for (String owner : SERVICES) {
            for (String database : SERVICES) {
                if (owner.equals(database)) {
                    continue;
                }
                for (String kind : List.of("owner", "app", "gate", "backup", "ro")) {
                    String role = owner + "_" + kind;
                    assertThatThrownBy(() -> Kernel.connect(database, role).close())
                            .as("%s must not reach db_%s", role, database)
                            .isInstanceOf(SQLException.class)
                            .hasMessageContaining("permission denied");
                }
            }
            assertThatThrownBy(() -> Kernel.connect(owner, "dr_restore").close())
                    .as("the restore role must not read the live db_%s", owner)
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");
        }
    }

    // ---- The runtime role cannot move the gate ----

    @Test
    void theRuntimeRoleHasNoRightToWriteTheGateOrItsEvents() {
        for (String service : SERVICES) {
            String app = service + "_app";
            for (String column : GATE_COLUMNS) {
                assertThat(privilege(
                                service,
                                "SELECT has_column_privilege('" + app + "', 'recovery_gate', '" + column
                                        + "', 'UPDATE')"))
                        .as("%s may update recovery_gate.%s", app, column)
                        .isFalse();
            }
            for (String right : List.of("INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
                assertThat(privilege(
                                service, "SELECT has_table_privilege('" + app + "', 'recovery_gate', '" + right + "')"))
                        .as("%s has table-level %s on recovery_gate", app, right)
                        .isFalse();
            }
            for (String right : List.of("INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
                assertThat(privilege(
                                service,
                                "SELECT has_table_privilege('" + app + "', 'recovery_gate_event', '" + right + "')"))
                        .as("%s has %s on recovery_gate_event", app, right)
                        .isFalse();
            }
            // What admission needs: to read both, and to lock the gate row, which PostgreSQL ties to UPDATE of one
            // column.
            assertThat(privilege(service, "SELECT has_table_privilege('" + app + "', 'recovery_gate', 'SELECT')"))
                    .isTrue();
            assertThat(privilege(service, "SELECT has_table_privilege('" + app + "', 'recovery_gate_event', 'SELECT')"))
                    .isTrue();
            assertThat(privilege(
                            service,
                            "SELECT has_column_privilege('" + app + "', 'recovery_gate', 'singleton', 'UPDATE')"))
                    .as("the one column that the row lock of admission needs")
                    .isTrue();
        }
    }

    @Test
    void aStatementOfTheRuntimeRoleCannotMoveTheGateEvenWhenItIsAdmitted() throws SQLException {
        for (String service : SERVICES) {
            String app = service + "_app";
            // The row lock that admission takes still works.
            assertThat(query(
                            service,
                            app,
                            "SELECT count(*) FROM (SELECT 1 FROM recovery_gate WHERE singleton FOR SHARE) g"))
                    .containsExactly("1");
            assertDenied(service, app, "permission denied", "UPDATE recovery_gate SET epoch = epoch + 1");
            assertDenied(service, app, "permission denied", "UPDATE recovery_gate SET phase = 'OPEN'");
            assertDenied(
                    service,
                    app,
                    "permission denied",
                    GATE_INSERT,
                    "UPDATE recovery_gate SET control_head = control_head");
            assertDenied(service, app, "permission denied", "UPDATE recovery_gate SET changed_at = now()");
            assertDenied(service, app, "permission denied", GATE_INSERT);
            assertDenied(service, app, "permission denied", "DELETE FROM recovery_gate");
            assertDenied(service, app, "permission denied", "DELETE FROM recovery_gate_event");
            assertDenied(service, app, "permission denied", "UPDATE recovery_gate_event SET epoch = epoch");
            assertDenied(service, app, "permission denied", "TRUNCATE recovery_gate");
            assertDenied(service, app, "permission denied", "TRUNCATE recovery_gate_event");
            // The column that the lock needs is no way to write: the row is refused to a role that cannot move the
            // gate.
            assertDenied(
                    service,
                    app,
                    "only the gate role changes the recovery gate",
                    "UPDATE recovery_gate SET singleton = true WHERE singleton");
            // Nor does a claimed admission change that. The runtime role can still state one, see the threat model.
            assertDenied(
                    service,
                    app,
                    "permission denied",
                    "SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text || ':REGULAR:OPEN', true)",
                    "UPDATE recovery_gate SET epoch = epoch");
        }
    }

    @Test
    void theRuntimeRoleCannotChangeASchemaTruncateOrChangeHowTriggersFire() {
        for (String service : SERVICES) {
            String app = service + "_app";
            String table = MONEY_TABLE.get(service);
            assertDenied(service, app, "permission denied", "TRUNCATE " + table);
            assertDenied(service, app, "must be owner", "ALTER TABLE " + table + " ADD COLUMN injected int");
            assertDenied(service, app, "must be owner", "ALTER TABLE " + table + " DISABLE TRIGGER ALL");
            assertDenied(service, app, "must be owner", "ALTER TABLE recovery_gate DISABLE TRIGGER ALL");
            assertDenied(service, app, "must be owner", "DROP TABLE " + table + " CASCADE");
            assertDenied(service, app, "must be owner", "DROP TRIGGER recovery_gate_guard ON recovery_gate");
            assertDenied(service, app, "permission denied", "CREATE TABLE injected (x int)");
            assertDenied(service, app, "permission denied", "CREATE TEMPORARY TABLE recovery_gate (x int)");
            assertDenied(
                    service,
                    app,
                    "permission denied",
                    "CREATE FUNCTION injected() RETURNS int AS 'SELECT 1' LANGUAGE sql");
            assertDenied(service, app, "permission denied", "CREATE SCHEMA injected");
            assertDenied(service, app, "permission denied", "SET session_replication_role = replica");
        }
    }

    // ---- The gate role touches the gate and nothing else ----

    @Test
    void theGateRoleMayMoveTheGateAndWriteItsEventsAndNothingElse() throws SQLException {
        for (String service : SERVICES) {
            String gate = service + "_gate";
            // The move that the coordinator makes: its event and the row in one transaction (rolled back here).
            run(service, gate, GATE_INSERT, "UPDATE recovery_gate SET changed_at = now()");
            // The database still refuses a move without its event.
            assertDenied(
                    service,
                    gate,
                    "needs its event",
                    "SELECT 1",
                    "UPDATE recovery_gate SET changed_at = now()",
                    "SET CONSTRAINTS ALL IMMEDIATE");
            // And a gate row that is not one, or an epoch that goes back.
            assertDenied(service, gate, "never decreases", "UPDATE recovery_gate SET epoch = epoch - 1");
            // It deletes and truncates nothing, and rewrites no event.
            assertDenied(service, gate, "permission denied", "DELETE FROM recovery_gate");
            assertDenied(service, gate, "permission denied", "TRUNCATE recovery_gate");
            assertDenied(service, gate, "permission denied", "UPDATE recovery_gate_event SET epoch = epoch");
            assertDenied(service, gate, "permission denied", "DELETE FROM recovery_gate_event");
            assertDenied(service, gate, "must be owner", "ALTER TABLE recovery_gate DISABLE TRIGGER ALL");
            assertDenied(service, gate, "permission denied", "CREATE TEMPORARY TABLE recovery_gate (x int)");
            assertDenied(service, gate, "permission denied", "CREATE TABLE injected (x int)");
            assertDenied(service, gate, "permission denied", "SET session_replication_role = replica");
        }
    }

    @Test
    void theGateRoleHasNoRightOnAnyOtherTableOrSequence() throws SQLException {
        for (String service : SERVICES) {
            String gate = service + "_gate";
            List<String> others = new ArrayList<>(tables(service));
            others.removeAll(List.of("recovery_gate", "recovery_gate_event"));
            assertThat(others)
                    .as("tables of %s", service)
                    .contains(MONEY_TABLE.get(service), "outbox_event", "flyway_schema_history");
            for (String table : others) {
                assertThat(privilege(
                                service,
                                "SELECT has_table_privilege('" + gate + "', '" + table
                                        + "', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')"))
                        .as("%s on %s", gate, table)
                        .isFalse();
                assertThat(privilege(
                                service,
                                "SELECT has_any_column_privilege('" + gate + "', '" + table
                                        + "', 'SELECT,INSERT,UPDATE,REFERENCES')"))
                        .as("%s on a column of %s", gate, table)
                        .isFalse();
            }
            for (String sequence : sequences(service)) {
                assertThat(privilege(
                                service,
                                "SELECT has_sequence_privilege('" + gate + "', '" + sequence
                                        + "', 'USAGE,SELECT,UPDATE')"))
                        .as("%s on sequence %s", gate, sequence)
                        .isFalse();
            }
            String table = MONEY_TABLE.get(service);
            assertDenied(service, gate, "permission denied", "SELECT count(*) FROM " + table);
            assertDenied(service, gate, "permission denied", "DELETE FROM " + table);
            assertDenied(service, gate, "permission denied", "TRUNCATE " + table);
            assertDenied(service, gate, "permission denied", "SELECT nextval('recovery_watermark')");
            // Admission is no way past a missing right: the role can state one and still write nothing.
            assertDenied(
                    service,
                    gate,
                    "permission denied",
                    "SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text || ':REGULAR:OPEN', true)",
                    "UPDATE " + table + " SET " + firstColumn(service, table) + " = " + firstColumn(service, table));
        }
    }

    private static String firstColumn(String service, String table) {
        return Databases.rows(
                        service,
                        "SELECT column_name FROM information_schema.columns WHERE table_schema = 'public'"
                                + " AND table_name = '" + table + "' ORDER BY ordinal_position LIMIT 1")
                .getFirst();
    }

    // ---- Backup and read-only roles read and write nothing ----

    @Test
    void backupAndReadOnlyRolesReadEveryTableAndWriteNone() throws SQLException {
        for (String service : SERVICES) {
            for (String kind : List.of("backup", "ro")) {
                String role = service + "_" + kind;
                for (String table : tables(service)) {
                    assertThat(privilege(
                                    service, "SELECT has_table_privilege('" + role + "', '" + table + "', 'SELECT')"))
                            .as("%s reads %s", role, table)
                            .isTrue();
                    assertThat(privilege(
                                    service,
                                    "SELECT has_table_privilege('" + role + "', '" + table
                                            + "', 'INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')"))
                            .as("%s writes %s", role, table)
                            .isFalse();
                    assertThat(privilege(
                                    service,
                                    "SELECT has_any_column_privilege('" + role + "', '" + table
                                            + "', 'INSERT,UPDATE,REFERENCES')"))
                            .as("%s writes a column of %s", role, table)
                            .isFalse();
                }
                for (String sequence : sequences(service)) {
                    assertThat(privilege(
                                    service,
                                    "SELECT has_sequence_privilege('" + role + "', '" + sequence
                                            + "', 'USAGE,UPDATE')"))
                            .as("%s advances or sets %s", role, sequence)
                            .isFalse();
                }
                assertThat(query(service, role, "SELECT count(*) FROM recovery_gate"))
                        .containsExactly("1");
                String table = MONEY_TABLE.get(service);
                assertThat(query(service, role, "SELECT count(*) >= 0 FROM " + table))
                        .containsExactly("t");
                assertDenied(service, role, "permission denied", "DELETE FROM " + table);
                assertDenied(service, role, "permission denied", "TRUNCATE " + table);
                assertDenied(service, role, "permission denied", "UPDATE recovery_gate SET changed_at = now()");
                assertDenied(service, role, "permission denied", GATE_INSERT);
                assertDenied(service, role, "permission denied", "SELECT nextval('recovery_watermark')");
                assertDenied(service, role, "permission denied", "SELECT setval('recovery_watermark', 1)");
                assertDenied(service, role, "must be owner", "ALTER TABLE " + table + " DISABLE TRIGGER ALL");
                assertDenied(service, role, "permission denied", "CREATE TEMPORARY TABLE injected (x int)");
                assertDenied(service, role, "permission denied", "CREATE TABLE injected (x int)");
                assertDenied(service, role, "permission denied", "SET session_replication_role = replica");
            }
        }
    }

    @Test
    void theReadOnlyRoleIsReadOnlyByDefaultAndByItsRights() throws SQLException {
        for (String service : SERVICES) {
            String role = service + "_ro";
            assertThat(query(service, role, "SHOW default_transaction_read_only"))
                    .containsExactly("on");
            // The setting is advice a session can reset. The refusal below comes from the missing right.
            assertDenied(
                    service,
                    role,
                    "permission denied",
                    "SET default_transaction_read_only = off",
                    "DELETE FROM " + MONEY_TABLE.get(service));
            // Left alone, a write is refused earlier, by the default of the role.
            assertThatThrownBy(() -> {
                        try (Connection connection = Kernel.connect(service, role);
                                Statement statement = connection.createStatement()) {
                            statement.execute("DELETE FROM " + MONEY_TABLE.get(service));
                        }
                    })
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("read-only transaction");
            // pg_dump of the money tables is the work of the backup role, so the read-only role cannot read sequences.
            assertDenied(service, role, "permission denied", "SELECT last_value FROM recovery_watermark");
        }
    }

    @Test
    void aTableThatTheOwnerCreatesLaterIsReadableByTheBackupAndReadOnlyRolesAndNotWritableByAnyone()
            throws SQLException {
        for (String service : SERVICES) {
            try (Connection owner = Kernel.connect(service, service + "_owner");
                    Statement statement = owner.createStatement()) {
                owner.setAutoCommit(false);
                try {
                    statement.execute("CREATE TABLE later_table (x int)");
                    statement.execute("CREATE SEQUENCE later_sequence");
                    for (String kind : List.of("backup", "ro")) {
                        assertThat(scalar(
                                        statement,
                                        "SELECT has_table_privilege('" + service + "_" + kind
                                                + "', 'later_table', 'SELECT')"))
                                .as("%s reads a later table", kind)
                                .isEqualTo("t");
                        assertThat(scalar(
                                        statement,
                                        "SELECT has_table_privilege('" + service + "_" + kind
                                                + "', 'later_table', 'INSERT,UPDATE,DELETE,TRUNCATE')"))
                                .isEqualTo("f");
                    }
                    assertThat(scalar(
                                    statement,
                                    "SELECT has_sequence_privilege('" + service
                                            + "_backup', 'later_sequence', 'SELECT')"))
                            .isEqualTo("t");
                    for (String kind : List.of("app", "gate")) {
                        assertThat(scalar(
                                        statement,
                                        "SELECT has_table_privilege('" + service + "_" + kind
                                                + "', 'later_table', 'SELECT,INSERT,UPDATE,DELETE')"))
                                .as("%s has nothing on a later table until a migration grants it", kind)
                                .isEqualTo("f");
                    }
                } finally {
                    owner.rollback();
                }
            }
        }
    }

    private static String scalar(Statement statement, String sql) throws SQLException {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    // ---- No function runs with the rights of its owner ----

    @Test
    void noFunctionOfAFinancialDatabaseRunsWithTheRightsOfItsOwnerUnlessJustified() {
        for (String service : SERVICES) {
            List<String> found = Databases.rows(service, SECURITY_DEFINER_FUNCTIONS);
            assertThat(found)
                    .as("SECURITY DEFINER functions of db_%s, which the owner decided not to use as a pattern", service)
                    .allSatisfy(
                            function -> assertThat(JUSTIFIED_SECURITY_DEFINER).containsKey(function));
            // Every function has the owner's own rights over its work only if invoker rights is what it was written
            // with.
            assertThat(Databases.value(
                            service,
                            "SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                                    + " WHERE n.nspname = 'public' AND p.prosecdef"))
                    .isEqualTo("0");
            assertThat(Databases.value(
                            service,
                            "SELECT count(*) > 5 FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                                    + " WHERE n.nspname = 'public' AND p.prokind = 'f'"))
                    .as("the catalog test sees the functions of db_%s", service)
                    .isEqualTo("t");
        }
    }

    /** A justified function has a pinned search path and no EXECUTE for PUBLIC. */
    private static boolean pinnedAndNotPublic(Statement statement, String regprocedure) throws SQLException {
        return scalar(
                        statement,
                        "SELECT coalesce(array_to_string(p.proconfig, ',') LIKE '%search_path=%', false)"
                                + " AND p.proacl IS NOT NULL AND NOT EXISTS (SELECT 1 FROM aclexplode(p.proacl) a"
                                + " WHERE a.grantee = 0 AND a.privilege_type = 'EXECUTE')"
                                + " FROM pg_proc p WHERE p.oid = '" + regprocedure + "'::regprocedure")
                .equals("t");
    }

    @Test
    void theCatalogCheckDetectsASecurityDefinerFunctionAndTellsAJustifiedOneFromAnUnjustifiedOne() throws SQLException {
        try (Connection owner = Kernel.connect("wallet", "wallet_owner");
                Statement statement = owner.createStatement()) {
            owner.setAutoCommit(false);
            try {
                statement.execute("CREATE SCHEMA probe");
                statement.execute(
                        "CREATE FUNCTION probe.bare() RETURNS int LANGUAGE sql SECURITY DEFINER AS 'SELECT 1'");
                statement.execute("CREATE FUNCTION probe.pinned() RETURNS int LANGUAGE sql SECURITY DEFINER"
                        + " SET search_path = pg_catalog, pg_temp AS 'SELECT 1'");
                statement.execute("REVOKE EXECUTE ON FUNCTION probe.pinned() FROM PUBLIC");
                List<String> found = new ArrayList<>();
                try (ResultSet result = statement.executeQuery(SECURITY_DEFINER_FUNCTIONS)) {
                    while (result.next()) {
                        found.add(result.getString(1));
                    }
                }
                assertThat(found).containsExactly("probe.bare()", "probe.pinned()");
                assertThat(pinnedAndNotPublic(statement, "probe.bare()")).isFalse();
                assertThat(pinnedAndNotPublic(statement, "probe.pinned()")).isTrue();
            } finally {
                owner.rollback();
            }
        }
    }

    // ---- A dump by the backup role restores, by a role that is no superuser ----

    @Test
    void aDumpByTheBackupRoleRestoresIntoAScratchDatabaseByTheRestoreRoleAndKeepsTheBoundaries() throws Exception {
        for (String service : SERVICES) {
            String file = "/tmp/db_" + service + ".privileges.dump";
            String scratch = "priv_" + service;
            try {
                Databases.dumpAsBackupRole(service, file);
                try (Connection restorer = Kernel.connectCluster("dr_restore");
                        Statement statement = restorer.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS db_" + scratch);
                    statement.execute("CREATE DATABASE db_" + scratch + " OWNER " + service + "_owner");
                }
                Databases.restoreAsRestoreRole(service, "db_" + scratch, file);

                // The same facts, read as the backup role from the live database and from the copy.
                String facts = "SELECT (SELECT count(*) FROM pg_tables WHERE schemaname = 'public') || '|'"
                        + " || (SELECT count(*) FROM recovery_gate) || '|'"
                        + " || (SELECT md5(string_agg(c.relname || ':' || coalesce(c.relacl::text, ''), ''"
                        + " ORDER BY c.relname)) FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace"
                        + " AND c.relkind IN ('r', 'S')) || '|'"
                        + " || (SELECT md5(string_agg(pg_get_functiondef(p.oid), '' ORDER BY p.proname, p.oid::regprocedure::text))"
                        + " FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f')";
                assertThat(query(scratch, service + "_backup", facts))
                        .as("the copy of %s", service)
                        .isEqualTo(query(service, service + "_backup", facts));

                // The restored privileges are the boundaries, not only the data.
                assertThat(Databases.scratchRows(
                                scratch,
                                "SELECT has_column_privilege('" + service
                                        + "_app', 'recovery_gate', 'epoch', 'UPDATE'),"
                                        + " has_column_privilege('" + service
                                        + "_gate', 'recovery_gate', 'epoch', 'UPDATE'),"
                                        + " has_table_privilege('" + service + "_backup', 'recovery_gate', 'SELECT'),"
                                        + " has_table_privilege('" + service + "_ro', 'recovery_gate', 'UPDATE')"))
                        .containsExactly("f|t|t|f");
            } finally {
                dropScratchAsRestoreRole(service, "db_" + scratch);
                Databases.removeServerFile(file);
            }
        }
    }

    /**
     * Drops a scratch database as the restore role, which becomes the owner role for the statement. It cannot use
     * FORCE, which needs the right to end the sessions of other roles, so it waits for the last session to end.
     */
    private static void dropScratchAsRestoreRole(String service, String database) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try (Connection restorer = Kernel.connectCluster("dr_restore");
                    Statement statement = restorer.createStatement()) {
                statement.execute("SET ROLE " + service + "_owner");
                statement.execute("DROP DATABASE IF EXISTS " + database);
                return;
            } catch (SQLException e) {
                if (attempt >= 50 || !e.getMessage().contains("being accessed by other users")) {
                    throw e;
                }
                Thread.sleep(200);
            }
        }
    }

    @Test
    void theRestoreRoleCannotReplaceALiveDatabase() throws SQLException {
        try (Connection restorer = Kernel.connectCluster("dr_restore");
                Statement statement = restorer.createStatement()) {
            assertThatThrownBy(() -> statement.execute("DROP DATABASE db_wallet"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("must be owner of database");
            assertThatThrownBy(() -> statement.execute("ALTER DATABASE db_wallet RENAME TO db_gone"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("must be owner of database");
            assertThatThrownBy(() -> statement.execute("CREATE ROLE injected"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");
        }
        assertThatThrownBy(() -> {
                    try (Connection backup = Kernel.connectCluster("wallet_backup");
                            Statement statement = backup.createStatement()) {
                        statement.execute("CREATE DATABASE db_by_backup");
                    }
                })
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied");
    }

    // ---- The service itself: the gate pool is required, and is another role ----

    @Test
    void aServiceWithoutItsGateCredentialDoesNotStart() {
        assertThatThrownBy(() -> kernel.startOwnerChild("ledger", "--EBENYRA_DB_GATE_PASSWORD="))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("The gate role is not configured");
    }

    @Test
    void aServiceConfiguredToMoveItsGateWithItsRuntimeRoleDoesNotStart() {
        assertThatThrownBy(() -> kernel.startOwnerChild(
                        "ledger",
                        "--ebenyra.gate-db.username=ledger_app",
                        "--EBENYRA_DB_GATE_PASSWORD=ledger-app-synthetic"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("the gate role must be another role");
    }

    @Test
    void theGatePoolRefusesTheRuntimeRoleAndAcceptsTheGateRole() {
        DriverManagerDataSource runtime =
                new DriverManagerDataSource(Kernel.jdbcUrl("wallet"), "wallet_app", "wallet-app-synthetic");
        JdbcClient app = JdbcClient.create(runtime);
        try (GateDatabase same = GateDatabase.open(
                new GateDatabaseProperties(Kernel.jdbcUrl("wallet"), "wallet_app", "wallet-app-synthetic", 1))) {
            assertThatThrownBy(() -> same.separateFrom(app))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("both wallet_app");
        }
        try (GateDatabase gate = GateDatabase.open(
                new GateDatabaseProperties(Kernel.jdbcUrl("wallet"), "wallet_gate", "wallet-gate-synthetic", 1))) {
            assertThat(gate.separateFrom(app)).isTrue();
            assertThat(gate.jdbc()
                            .sql("SELECT current_user")
                            .query(String.class)
                            .single())
                    .isEqualTo("wallet_gate");
        }
    }

    @Test
    void theGateOfEveryRunningServiceWasMovedThroughTheGateRole() {
        // The kernel opened the services: each coordinator moved its gate from fenced to open and wrote the event
        // of it. The runtime role has no right to do either, so the gate role did.
        for (String service : SERVICES) {
            assertThat(Databases.value(service, "SELECT phase FROM recovery_gate"))
                    .isEqualTo("OPEN");
            assertThat(Long.parseLong(Databases.value(service, "SELECT count(*) FROM recovery_gate_event")))
                    .as("gate events of %s", service)
                    .isGreaterThanOrEqualTo(1);
        }
    }
}
