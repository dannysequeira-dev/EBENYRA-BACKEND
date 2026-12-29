package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.outbox.OutboxRelay;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** A database of S14 or S10 that already holds facts is taken over by the relay: history stays and nothing is invented. */
class OutboxCutoverIT {

    private static final String OWNER = "market_publication_owner";
    private static final String PASSWORD = "market_publication-owner-synthetic";

    @Test
    void excludedHistoryIsRecordedApartFromDeliveredAndNeverSent() {
        String schema = "cutover_" + UUID.randomUUID().toString().substring(0, 8);
        String url = CatalogStack.jdbcUrl("market_publication");
        var database = new DriverManagerDataSource(url + "?currentSchema=" + schema, OWNER, PASSWORD);
        migrate(url, schema, "6");
        JdbcClient jdbc = JdbcClient.create(database);
        UUID legacy = fact(jdbc, "MarketOpened", "{\"marketId\":\"m\"}");
        UUID current = fact(jdbc, "MarketOpened", "{\"marketId\":\"m\",\"selections\":[]}");
        String before = history(jdbc);

        migrate(url, schema, "latest");

        assertThat(history(jdbc)).isEqualTo(before);
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_exclusion")).containsExactly(legacy);
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_delivery")).isEmpty();
        List<UUID> sent = new ArrayList<>();
        var relay = new OutboxRelay(jdbc, CatalogStack.JSON, (fact, record) -> sent.add(fact.eventId()));
        assertThat(relay.relay(10)).isEqualTo(1);
        assertThat(relay.relay(10)).isZero();
        assertThat(sent).containsExactly(current);
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_delivery")).containsExactly(current);
    }

    @Test
    void theEarlierSelectionFactsOfTheMarketOwnerAreExcludedAndEverythingElseIsSent() {
        String schema = "cutover_" + UUID.randomUUID().toString().substring(0, 8);
        String url = CatalogStack.jdbcUrl("market_catalog");
        var database = new DriverManagerDataSource(
                url + "?currentSchema=" + schema, "market_catalog_owner", "market_catalog-owner-synthetic");
        // As V1 left it: every selection fact of a market shares the market's identity and differs by subject.
        flyway(url, schema, "market_catalog", "1");
        JdbcClient jdbc = JdbcClient.create(database);
        UUID market = UUID.randomUUID();
        UUID home = marketFact(jdbc, "SelectionDefined", "Market", market, "home");
        UUID away = marketFact(jdbc, "SelectionDefined", "Market", market, "away");
        UUID defined = marketFact(jdbc, "MarketDefined", "Market", market, "market");
        String before = history(jdbc);

        flyway(url, schema, "market_catalog", "latest");
        UUID later = marketFact(jdbc, "SelectionDefined", "MarketSelection", UUID.randomUUID(), "draw");

        assertThat(jdbc.sql("SELECT md5(string_agg(o::text, ',' ORDER BY o.sequence)) FROM outbox_event o"
                                + " WHERE o.event_id <> :later")
                        .param("later", later)
                        .query(String.class)
                        .single())
                .isEqualTo(before);
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_exclusion")).containsExactlyInAnyOrder(home, away);
        List<UUID> sent = new ArrayList<>();
        var relay = new OutboxRelay(jdbc, CatalogStack.JSON, (fact, record) -> sent.add(fact.eventId()));
        assertThat(relay.relay(10)).isEqualTo(2);
        assertThat(relay.relay(10)).isZero();
        assertThat(sent).containsExactly(defined, later);
    }

    @Test
    void anInterruptedPublicationKeepsItsMarkerAndSendsTheSameFactAgain() throws Exception {
        String schema = "cutover_" + UUID.randomUUID().toString().substring(0, 8);
        String url = CatalogStack.jdbcUrl("market_publication");
        var database = new DriverManagerDataSource(url + "?currentSchema=" + schema, OWNER, PASSWORD);
        migrate(url, schema, "latest");
        JdbcClient jdbc = JdbcClient.create(database);
        List<String> sent = new ArrayList<>();
        UUID first;
        UUID second;
        // A lower sequence that commits after a higher one is still sent.
        try (var open = database.getConnection()) {
            open.setAutoCommit(false);
            JdbcClient late =
                    JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(open, true));
            first = fact(late, "MarketOpened", "{\"n\":1}");
            second = fact(jdbc, "MarketOpened", "{\"n\":2}");
            var relay =
                    new OutboxRelay(jdbc, CatalogStack.JSON, (fact, record) -> sent.add(fact.eventId() + " " + record));
            assertThat(relay.relay(10)).isEqualTo(1);
            open.commit();
        }
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_pending")).containsExactly(first);

        // The sink took it and the process stopped before the record was written.
        List<String> attempts = new ArrayList<>();
        var broken = new OutboxRelay(jdbc, CatalogStack.JSON, (fact, record) -> {
            attempts.add(fact.eventId() + " " + record);
            throw new IllegalStateException("stopped");
        });
        assertThatThrownBy(() -> broken.relay(10)).hasMessage("stopped");
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_pending")).containsExactly(first);
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_delivery")).containsExactly(second);

        sent.clear();
        new OutboxRelay(jdbc, CatalogStack.JSON, (fact, record) -> sent.add(fact.eventId() + " " + record)).relay(10);
        // The same identity and content, hash included.
        assertThat(sent).isEqualTo(attempts);
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_pending")).isEmpty();

        // A write that is rolled back leaves no marker.
        try (var open = database.getConnection()) {
            open.setAutoCommit(false);
            fact(
                    JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(open, true)),
                    "MarketOpened",
                    "{\"n\":3}");
            open.rollback();
        }
        assertThat(ids(jdbc, "SELECT event_id FROM outbox_pending")).isEmpty();
    }

    private static UUID marketFact(JdbcClient jdbc, String type, String aggregate, UUID id, String subject) {
        UUID event = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, subject, tenant_id, occurred_at, causation_id, actor, producer,
                            idempotency_key, payload, payload_hash)
                        VALUES (:event, :type, 1, :aggregate, :id, 1, :subject, :tenant, now(), 'c', 'operations',
                            'market-catalog', 'k', '{}', repeat('0', 64))""")
                .param("event", event)
                .param("type", type)
                .param("aggregate", aggregate)
                .param("id", id)
                .param("subject", subject)
                .param("tenant", UUID.randomUUID())
                .update();
        return event;
    }

    private static void flyway(String url, String schema, String service, String target) {
        Flyway.configure()
                .dataSource(url, service + "_owner", service + "-owner-synthetic")
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/" + service)
                .target(target)
                .load()
                .migrate();
    }

    private static void migrate(String url, String schema, String target) {
        Flyway.configure()
                .dataSource(url, OWNER, PASSWORD)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/market_publication")
                .target(target)
                .load()
                .migrate();
    }

    private static UUID fact(JdbcClient jdbc, String type, String payload) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,
                            aggregate_version, tenant_id, book_id, producer, payload)
                        VALUES (:id, :type, 1, 'MarketOffer', :aggregate, 1, :tenant, :book, 'market-publication',
                            CAST(:payload AS jsonb))""")
                .param("id", id)
                .param("type", type)
                .param("aggregate", UUID.randomUUID())
                .param("tenant", UUID.randomUUID())
                .param("book", UUID.randomUUID())
                .param("payload", payload)
                .update();
        return id;
    }

    private static String history(JdbcClient jdbc) {
        return jdbc.sql("SELECT md5(string_agg(o::text, ',' ORDER BY o.sequence)) FROM outbox_event o")
                .query(String.class)
                .single();
    }

    private static List<UUID> ids(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query(UUID.class).list();
    }
}
