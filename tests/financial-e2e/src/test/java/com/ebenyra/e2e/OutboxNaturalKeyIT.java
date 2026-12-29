package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.infrastructure.outbox.Outbox;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * RB-7 (ADR-024 D3) for the financial outboxes: derived identity on the real write paths, and the forward migration
 * that makes the natural key unique, on empty, populated, restored and duplicate-holding databases.
 */
class OutboxNaturalKeyIT {

    /** A service, the version before the natural key and the version that adds it. */
    private static final String SERVICES = """
            wallet, 10, 11
            ledger, 6, 7
            transactions, 13, 14
            reconciliation, 12, 13
            """;

    private Kernel kernel;
    private String scratch;

    @AfterEach
    void cleanUp() {
        if (kernel != null) {
            kernel.close();
        }
        if (scratch != null) {
            Databases.administer("DROP DATABASE IF EXISTS db_" + scratch + " WITH (FORCE)");
            Databases.administer("DROP DATABASE IF EXISTS db_" + scratch + "_copy WITH (FORCE)");
            Databases.onServer("rm -f /tmp/db_" + scratch + ".dump");
        }
    }

    @Test
    void everyFinancialFactHasTheIdentityDerivedFromItsNaturalKey() throws Exception {
        kernel = new Kernel();
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "10.00");
        succeeded(kernel.cancel(Kernel.CASINO, reservation, key()));
        Databases.fresh("reconciliation");
        try (var reconciliation = kernel.startReconciliation()) {
            Response run = kernel.post(
                    Kernel.url(reconciliation), Kernel.OPERATIONS, "/v1/reconciliation/runs", kernel.body());
            assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        }

        for (String service : List.of("wallet", "ledger", "transactions", "reconciliation")) {
            List<String> facts = Databases.rows(service, """
                    SELECT event_id, producer, book_id, aggregate_type, aggregate_id, event_type, aggregate_version
                    FROM outbox_event WHERE tenant_id = ?""", kernel.tenant);
            assertThat(facts).as(service).isNotEmpty();
            for (String fact : facts) {
                String[] column = fact.split("\\|");
                assertThat(column[0])
                        .as(service + " " + column[5])
                        .isEqualTo(Outbox.identityOf(
                                        column[1],
                                        new Scope(kernel.tenant, UUID.fromString(column[2])),
                                        column[3],
                                        UUID.fromString(column[4]),
                                        column[5],
                                        Long.parseLong(column[6]))
                                .toString());
            }
        }
    }

    @Test
    void aCoordinatedSetOfTheEarlierSchemaRestoresMigratesAndAcceptsANewWrite() throws Exception {
        List<String> money = List.of("wallet", "ledger", "transactions");
        Map<String, String> earlier = Map.of("wallet", "10", "ledger", "6", "transactions", "13");
        money.forEach(Databases::fresh);
        Kernel.extraArguments = service -> List.of("--spring.flyway.target=" + earlier.get(service));
        try (Kernel old = new Kernel()) {
            old.fundedWallet("100.00");
            money.forEach(Databases::dump);
        } finally {
            Kernel.extraArguments = null;
        }
        Map<String, List<String>> history = new LinkedHashMap<>();
        // The later schema, with work of its own, is what the restore replaces.
        kernel = new Kernel();
        kernel.fundedWallet("7.00");
        kernel.close();
        money.forEach(Databases::dropAndRestore);
        for (String service : money) {
            assertThat(version(service)).isEqualTo(earlier.get(service));
            history.put(service, Databases.rows(service, "SELECT event_id, payload FROM outbox_event ORDER BY 1"));
            assertThat(history.get(service)).as(service).isNotEmpty();
        }

        kernel = new Kernel();
        UUID wallet = kernel.fundedWallet("25.00");

        assertThat(kernel.balance(wallet).available()).isEqualTo("25.00");
        for (String service : money) {
            assertThat(version(service)).isNotEqualTo(earlier.get(service));
            assertThat(Databases.value(
                            service, "SELECT count(*) FROM pg_constraint WHERE conname = 'outbox_event_natural_key'"))
                    .isEqualTo("1");
            assertThat(Databases.rows(service, "SELECT event_id, payload FROM outbox_event ORDER BY 1"))
                    .containsAll(history.get(service));
        }
    }

    private static String version(String service) {
        return Databases.value(service, "SELECT max(version::int) FROM flyway_schema_history WHERE success");
    }

    @ParameterizedTest
    @CsvSource(textBlock = SERVICES)
    void theMigrationKeepsEarlierFactsAndRefusesASecondFactWithTheirKey(String service, String before, String after)
            throws SQLException {
        create(service);
        flyway(service, scratch).target(before).load().migrate();
        UUID aggregate = UUID.randomUUID();
        seed(service, scratch, UUID.randomUUID(), aggregate, 1);
        seed(service, scratch, UUID.randomUUID(), aggregate, 2);
        List<String> history = facts(scratch);
        // A dump of the earlier schema, as a coordinated set taken before the migration holds it.
        Databases.onServer(
                "pg_dump -U sandbox_admin --format=custom --file=/tmp/db_" + scratch + ".dump db_" + scratch);

        flyway(service, scratch).target(after).load().migrate();

        assertThat(facts(scratch)).isEqualTo(history);
        assertThatThrownBy(() -> seed(service, scratch, UUID.randomUUID(), aggregate, 2))
                .hasMessageContaining("outbox_event_natural_key");
        seed(service, scratch, UUID.randomUUID(), aggregate, 3);

        String copy = scratch + "_copy";
        Databases.administer("CREATE DATABASE db_" + copy + " OWNER " + service + "_owner");
        Databases.onServer(
                "pg_restore -U sandbox_admin --exit-on-error --dbname=db_" + copy + " /tmp/db_" + scratch + ".dump");
        flyway(service, copy).target(after).load().migrate();
        assertThat(facts(copy)).isEqualTo(history);
        assertThatThrownBy(() -> seed(service, copy, UUID.randomUUID(), aggregate, 1))
                .hasMessageContaining("outbox_event_natural_key");
    }

    @ParameterizedTest
    @CsvSource(textBlock = SERVICES)
    void theMigrationFailsAsAWholeAndKeepsEveryRowWhenTwoFactsShareAKey(String service, String before, String after)
            throws SQLException {
        create(service);
        flyway(service, scratch).target(before).load().migrate();
        UUID aggregate = UUID.randomUUID();
        seed(service, scratch, UUID.randomUUID(), aggregate, 1);
        seed(service, scratch, UUID.randomUUID(), aggregate, 1);
        List<String> history = facts(scratch);

        assertThatThrownBy(() -> flyway(service, scratch).target(after).load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("outbox_event_natural_key");

        assertThat(facts(scratch)).isEqualTo(history);
        assertThat(Databases.scratchRows(scratch, "SELECT max(version::int) FROM flyway_schema_history WHERE success"))
                .containsExactly(before);
    }

    private void create(String service) throws SQLException {
        scratch = "rb7_" + service;
        Databases.administer("DROP DATABASE IF EXISTS db_" + scratch + " WITH (FORCE)");
        Databases.administer("CREATE DATABASE db_" + scratch + " OWNER " + service + "_owner");
        try (Connection connection = DriverManager.getConnection(
                        Kernel.jdbcUrl(scratch), "sandbox_admin", "sandbox-admin-synthetic");
                Statement statement = connection.createStatement()) {
            statement.execute("GRANT USAGE, CREATE ON SCHEMA public TO " + service + "_owner");
        }
    }

    private static FluentConfiguration flyway(String service, String database) {
        return Flyway.configure()
                .dataSource(Kernel.jdbcUrl(database), service + "_owner", service + "-owner-synthetic")
                .locations("classpath:db/" + service);
    }

    /** A fact as an earlier release wrote it: a random identifier, outside the admission of a running service. */
    private static void seed(String service, String database, UUID event, UUID aggregate, long version)
            throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                        Kernel.jdbcUrl(database), service + "_owner", service + "-owner-synthetic");
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("ALTER TABLE outbox_event DISABLE TRIGGER outbox_event_admitted");
            statement.execute("INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type,"
                    + " aggregate_id, aggregate_version, tenant_id, book_id, producer, payload) VALUES ('" + event
                    + "', 'Synthetic', 1, 'Synthetic', '" + aggregate + "', " + version + ", '" + UUID.randomUUID()
                    + "', '" + UUID.randomUUID() + "', '" + service + "', '{}')");
            statement.execute("ALTER TABLE outbox_event ENABLE TRIGGER outbox_event_admitted");
            connection.commit();
        }
    }

    private static List<String> facts(String database) {
        return Databases.scratchRows(
                database, "SELECT event_id, aggregate_id, aggregate_version, payload FROM outbox_event ORDER BY 1");
    }
}
