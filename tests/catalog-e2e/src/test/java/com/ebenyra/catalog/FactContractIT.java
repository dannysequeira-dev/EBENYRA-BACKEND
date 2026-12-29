package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.MarketFixtures.TEMPLATES;
import static com.ebenyra.catalog.MarketFixtures.TYPES;
import static com.ebenyra.catalog.MarketFixtures.binding;
import static com.ebenyra.catalog.MarketFixtures.outcome;
import static com.ebenyra.catalog.MarketFixtures.specifier;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Every fact that the catalog owners actually committed obeys the contract that a consumer will be built on. */
class FactContractIT {

    @Test
    void theCommittedFactsOfTheCatalogOwnersObeyTheirContracts() throws IOException, SQLException {
        try (var stack = new CatalogStack()) {
            var markets = new MarketFixtures(stack);
            var events = new EventFixtures(stack);
            String code = "W" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
            UUID sport = events.sport(code);
            var game = markets.game(events, sport, code);
            UUID type = markets.active(TYPES, code, MarketFixtures.total());
            UUID template =
                    markets.active(TEMPLATES, code, binding(type, sport, List.of("REGULATION"), List.of(), List.of()));
            ok(markets.market(markets.marketBody(
                    game.event(),
                    template,
                    "REGULATION",
                    List.of(specifier("line", "2.5")),
                    List.of(outcome("OVER"), outcome("UNDER")),
                    true)));
        }
        FactContract contract = FactContract.published();

        List<String> problems = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String producer : List.of("sports-catalog", "event-lifecycle", "market-catalog")) {
            String database = producer.replace('-', '_');
            try (var connection = CatalogStack.connect(database, "owner");
                    var statement = connection.createStatement();
                    var rows = statement.executeQuery(
                            "SELECT event_type, schema_version, aggregate_type, payload::text FROM outbox_event")) {
                while (rows.next()) {
                    seen.add(rows.getString(1));
                    problems.addAll(contract.problems(
                            producer,
                            rows.getString(1),
                            rows.getInt(2),
                            rows.getString(3),
                            CatalogStack.JSON.readTree(rows.getString(4))));
                }
            }
        }

        assertThat(problems).isEmpty();
        assertThat(seen)
                .contains(
                        "SportRegistered", "EventCreated", "MarketDefined", "SelectionDefined", "CompetitionPublished");
    }

    @Test
    void anUnknownTypeFieldVersionOrShapeIsNamed() throws IOException {
        FactContract contract = FactContract.published();
        var bad = CatalogStack.JSON.readTree("{\"eventId\":\"not-a-uuid\",\"surprise\":1}");

        assertThat(contract.problems("event-lifecycle", "EventCreated", 2, "Market", bad))
                .hasSize(5);
        assertThat(contract.problems("event-lifecycle", "EventRenamed", 1, "Event", bad))
                .containsExactly("no contract for EventRenamed of event-lifecycle");
        contract.producers()
                .propertyNames()
                .forEach(producer -> contract.producers()
                        .get(producer)
                        .get("exclusive")
                        .forEach(group -> group.forEach(name -> assertThat(contract.producers()
                                        .get(producer)
                                        .get("facts")
                                        .has(name.asString()))
                                .isTrue())));
    }
}
