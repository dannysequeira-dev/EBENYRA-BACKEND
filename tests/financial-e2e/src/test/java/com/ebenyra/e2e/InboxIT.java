package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.outbox.Inbox;
import com.ebenyra.infrastructure.outbox.Inbox.Fact;
import com.ebenyra.infrastructure.outbox.Inbox.Slots;
import com.ebenyra.infrastructure.outbox.Inbox.Verdict;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** The generic inbox of RB-7 (ADR-024 D3) on a real database of its own, built from the shipped statements. */
class InboxIT {

    private static final String SCRATCH = "rb7_inbox";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final UUID aggregate = UUID.randomUUID();
    private final UUID tenant = UUID.randomUUID();
    private JdbcClient jdbc;
    private TransactionTemplate transaction;

    @BeforeEach
    void createInbox() throws SQLException, IOException {
        Databases.administer("DROP DATABASE IF EXISTS db_" + SCRATCH + " WITH (FORCE)");
        Databases.administer("CREATE DATABASE db_" + SCRATCH);
        try (var schema = Inbox.class.getResourceAsStream("/ebenyra/inbox-schema.sql");
                Connection connection = DriverManager.getConnection(
                        Kernel.jdbcUrl(SCRATCH), "sandbox_admin", "sandbox-admin-synthetic");
                Statement statement = connection.createStatement()) {
            statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
        }
        connect(SCRATCH);
    }

    @AfterEach
    void dropInbox() {
        Databases.administer("DROP DATABASE IF EXISTS db_" + SCRATCH + " WITH (FORCE)");
        Databases.administer("DROP DATABASE IF EXISTS db_" + SCRATCH + "_copy WITH (FORCE)");
        Databases.onServer("rm -f /tmp/db_" + SCRATCH + ".dump");
    }

    private void connect(String database) {
        var source = new DriverManagerDataSource(Kernel.jdbcUrl(database), "sandbox_admin", "sandbox-admin-synthetic");
        jdbc = JdbcClient.create(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    private Inbox inbox() {
        return new Inbox(
                jdbc,
                "projection/1",
                Map.of(
                        "owner",
                        Slots.perType(Map.of("Committed", "Finished", "Rejected", "Finished")),
                        "wallet",
                        Slots.oneFactPerVersion()));
    }

    private Fact fact(UUID event, String type, long version, String payload) {
        return new Fact(event, "owner", type, 1, "Thing", aggregate, version, tenant, null, JSON.readTree(payload));
    }

    private Verdict receive(Fact fact) {
        return transaction.execute(status -> inbox().receive(fact));
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    @Test
    void aRepeatedDeliveryIsRecognisedByItsIdentifierAndByItsKeyWhateverTheEncoding() {
        UUID event = UUID.randomUUID();
        assertThat(receive(fact(event, "Changed", 1, "{\"a\":1,\"b\":\"x\"}"))).isEqualTo(Verdict.APPLY);
        assertThat(receive(fact(event, "Changed", 1, "{\"b\":\"x\",\"a\":1}"))).isEqualTo(Verdict.DUPLICATE);
        // A historical random identifier and the derived one of the same fact written again after a restore.
        assertThat(receive(fact(UUID.randomUUID(), "Changed", 1, "{\"a\":1,\"b\":\"x\"}")))
                .isEqualTo(Verdict.DUPLICATE);
        assertThat(count("inbox_message")).isOne();
        assertThat(jdbc.sql("SELECT deliveries FROM inbox_message")
                        .query(Long.class)
                        .single())
                .isEqualTo(3);
        assertThat(count("inbox_conflict")).isZero();
    }

    @Test
    void otherContentUnderAKnownKeyOrIdentifierIsKeptAsEvidenceAndQuarantinesTheAggregate() {
        UUID event = UUID.randomUUID();
        assertThat(receive(fact(event, "Changed", 1, "{\"a\":1}"))).isEqualTo(Verdict.APPLY);
        // The same identifier, as a restored owner that reaches the same version with another effect derives it.
        assertThat(receive(fact(event, "Changed", 1, "{\"a\":2}"))).isEqualTo(Verdict.CONFLICT);
        assertThat(receive(fact(UUID.randomUUID(), "Changed", 1, "{\"a\":3}"))).isEqualTo(Verdict.CONFLICT);
        // Nothing further is applied for this aggregate, and a redelivery of the accepted fact stays harmless.
        assertThat(receive(fact(UUID.randomUUID(), "Changed", 2, "{\"a\":4}"))).isEqualTo(Verdict.CONFLICT);
        assertThat(receive(fact(event, "Changed", 1, "{\"a\":1}"))).isEqualTo(Verdict.DUPLICATE);
        assertThat(count("inbox_message")).isOne();
        assertThat(count("inbox_conflict")).isEqualTo(3);
        assertThat(inbox().quarantined("owner", aggregate)).isTrue();
    }

    @Test
    void twoOutcomesThatExcludeEachOtherAreAConflictAndNotTwoFacts() {
        assertThat(receive(fact(UUID.randomUUID(), "Rejected", 1, "{}"))).isEqualTo(Verdict.APPLY);
        assertThat(receive(fact(UUID.randomUUID(), "Committed", 1, "{}"))).isEqualTo(Verdict.CONFLICT);
    }

    @Test
    void anotherTypeAtAVersionOfAProducerThatStatesOneFactPerVersionIsAConflict() {
        assertThat(receive(walletFact("FundsReserved"))).isEqualTo(Verdict.APPLY);
        // What a wallet restored from before the hold can state at the same version.
        assertThat(receive(walletFact("WalletBalanceChanged"))).isEqualTo(Verdict.CONFLICT);
        assertThat(inbox().quarantined("wallet", aggregate)).isTrue();
    }

    private Fact walletFact(String type) {
        return new Fact(
                UUID.randomUUID(), "wallet", type, 1, "Wallet", aggregate, 5, tenant, null, JSON.readTree("{}"));
    }

    @Test
    void aFactOfAProducerThatWasNotDeclaredIsRefused() {
        Fact stranger = new Fact(
                UUID.randomUUID(), "stranger", "Changed", 1, "Thing", aggregate, 1, tenant, null, JSON.readTree("{}"));

        assertThatThrownBy(() -> receive(stranger)).hasMessageContaining("accepts no facts of stranger");
    }

    @Test
    void quarantineEvidenceCannotBeChangedOrRemoved() {
        receive(fact(UUID.randomUUID(), "Changed", 1, "{\"a\":1}"));
        receive(fact(UUID.randomUUID(), "Changed", 1, "{\"a\":2}"));

        for (String statement : List.of(
                "UPDATE inbox_conflict SET aggregate_id = gen_random_uuid()",
                "DELETE FROM inbox_conflict",
                "TRUNCATE inbox_conflict")) {
            assertThatThrownBy(() -> jdbc.sql(statement).update()).hasMessageContaining("append-only");
        }
    }

    @Test
    void concurrentDeliveriesOfContradictingFactsApplyOneAndQuarantineTheRest() throws Exception {
        List<Fact> facts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            facts.add(fact(UUID.randomUUID(), "Changed", 1, "{\"a\":" + i + "}"));
        }

        List<Verdict> verdicts = receiveTogether(facts);

        assertThat(verdicts).filteredOn(Verdict.APPLY::equals).hasSize(1);
        assertThat(verdicts).filteredOn(Verdict.CONFLICT::equals).hasSize(7);
    }

    @Test
    void aTransactionThatKeepsItsFirstSnapshotIsRefused() {
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);

        assertThatThrownBy(() -> receive(fact(UUID.randomUUID(), "Changed", 1, "{}")))
                .hasMessageContaining("READ COMMITTED");
        assertThat(count("inbox_message")).isZero();
    }

    @Test
    void aBinaryFloatingPointNumberIsRefused() {
        Fact fact = fact(UUID.randomUUID(), "Changed", 1, "{\"a\":[1.5]}");

        assertThatThrownBy(() -> receive(fact)).hasMessageContaining("exact number");
        assertThat(count("inbox_message")).isZero();
    }

    @Test
    void theEvidenceOfOneAggregateIsBoundedInRowsAndInSize() {
        receive(fact(UUID.randomUUID(), "Changed", 1, "{}"));
        String large = "{\"a\":\"" + "x".repeat(70_000) + "\"}";

        for (int i = 0; i < 25; i++) {
            assertThat(receive(fact(UUID.randomUUID(), "Changed", 1, large))).isEqualTo(Verdict.CONFLICT);
        }

        assertThat(count("inbox_conflict")).isEqualTo(20);
        assertThat(jdbc.sql("SELECT max(length(content)) FROM inbox_conflict")
                        .query(Integer.class)
                        .single())
                .isEqualTo(65_536);
    }

    @Test
    void theReceiptEndsWithTheTransactionOfItsEffect() {
        Fact fact = fact(UUID.randomUUID(), "Changed", 1, "{}");
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                    assertThat(inbox().receive(fact)).isEqualTo(Verdict.APPLY);
                    throw new IllegalStateException("the effect failed");
                }))
                .hasMessage("the effect failed");
        assertThat(count("inbox_message")).isZero();
        assertThat(receive(fact)).isEqualTo(Verdict.APPLY);
        assertThatThrownBy(() -> inbox().receive(fact)).hasMessageContaining("transaction of its effect");
    }

    @Test
    void concurrentDeliveriesOfOneFactApplyItOnce() throws Exception {
        List<Fact> facts = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            facts.add(fact(UUID.randomUUID(), "Changed", 1, "{}"));
        }

        List<Verdict> verdicts = receiveTogether(facts);

        assertThat(verdicts).filteredOn(Verdict.APPLY::equals).hasSize(1);
        assertThat(verdicts).filteredOn(Verdict.DUPLICATE::equals).hasSize(15);
    }

    private List<Verdict> receiveTogether(List<Fact> facts) throws Exception {
        List<Callable<Verdict>> deliveries = new ArrayList<>();
        for (Fact fact : facts) {
            deliveries.add(() -> receive(fact));
        }
        List<Verdict> verdicts = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(8)) {
            for (Future<Verdict> delivery : executor.invokeAll(deliveries)) {
                verdicts.add(delivery.get());
            }
        }
        return verdicts;
    }

    @Test
    void aRestoredInboxRecognisesAReplayOfWhatItHeldAndAppliesWhatItLost() throws SQLException {
        Fact held = fact(UUID.randomUUID(), "Changed", 1, "{}");
        Fact lost = fact(UUID.randomUUID(), "Changed", 2, "{}");
        assertThat(receive(held)).isEqualTo(Verdict.APPLY);
        Databases.onServer(
                "pg_dump -U sandbox_admin --format=custom --file=/tmp/db_" + SCRATCH + ".dump db_" + SCRATCH);
        assertThat(receive(lost)).isEqualTo(Verdict.APPLY);
        Databases.administer("CREATE DATABASE db_" + SCRATCH + "_copy");
        Databases.onServer("pg_restore -U sandbox_admin --exit-on-error --dbname=db_" + SCRATCH + "_copy /tmp/db_"
                + SCRATCH + ".dump");

        connect(SCRATCH + "_copy");

        assertThat(receive(held)).isEqualTo(Verdict.DUPLICATE);
        assertThat(receive(lost)).isEqualTo(Verdict.APPLY);
    }
}
