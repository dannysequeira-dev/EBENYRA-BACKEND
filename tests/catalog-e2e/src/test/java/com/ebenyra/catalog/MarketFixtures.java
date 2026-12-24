package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Synthetic market types, templates and markets. None of them is a house rule or an offer. */
final class MarketFixtures {

    static final String TYPES = "/internal/v1/market-types";
    static final String TEMPLATES = "/internal/v1/market-templates";
    static final String MARKETS_API = "/internal/v1/markets";

    private final CatalogStack stack;

    MarketFixtures(CatalogStack stack) {
        this.stack = stack;
    }

    static Map<String, Object> rule(String name, String kind, Object... more) {
        Map<String, Object> rule = new LinkedHashMap<>(Map.of("name", name, "kind", kind, "required", true));
        for (int i = 0; i < more.length; i += 2) {
            rule.put((String) more[i], more[i + 1]);
        }
        return rule;
    }

    /** Which side scores first in a time window of a period, or none. */
    static Map<String, Object> firstScorerInWindow() {
        return Map.of(
                "type",
                Map.of(
                        "specifiers", List.of(rule("event", "EVENT_TYPE"), rule("window", "ELAPSED_INTERVAL")),
                        "participants", "SIDES",
                        "outcomes", List.of("NONE")));
    }

    static Map<String, Object> total() {
        return Map.of(
                "type",
                Map.of(
                        "specifiers", List.of(rule("line", "DECIMAL", "scale", 2)),
                        "participants", "NONE",
                        "outcomes", List.of("OVER", "UNDER")));
    }

    static Map<String, Object> binding(
            UUID type, UUID sport, List<String> periods, List<String> eventTypes, List<String> statistics) {
        return Map.of(
                "template",
                Map.of(
                        "typeId", type,
                        "typeRevision", 1,
                        "sportId", sport,
                        "sportRevision", 1,
                        "periods", periods,
                        "eventTypes", eventTypes,
                        "statistics", statistics,
                        "ruleContractId", "SYNTHETIC-RULE",
                        "ruleContractVersion", 1));
    }

    UUID create(String collection, String code, Object content) {
        return UUID.fromString(ok(post(
                        stack.markets,
                        OPERATIONS,
                        collection,
                        stack.command("code", code, "name", code, "content", content)))
                .body()
                .get("id")
                .asString());
    }

    CatalogStack.Response activate(String collection, UUID id, int revision) {
        return post(
                stack.markets,
                OPERATIONS,
                collection + "/" + id + "/revisions/" + revision + "/activation",
                stack.command());
    }

    UUID active(String collection, String code, Object content) {
        UUID id = create(collection, code, content);
        ok(activate(collection, id, 1));
        return id;
    }

    static Map<String, Object> specifier(String name, Object value) {
        return Map.of("name", name, "value", value);
    }

    static Map<String, Object> outcome(String outcome) {
        return Map.of("outcome", outcome);
    }

    static Map<String, Object> participant(UUID id) {
        return Map.of("participantId", id);
    }

    Map<String, Object> marketBody(
            UUID event, UUID template, String period, List<?> specifiers, List<?> selections, boolean define) {
        return stack.command(
                "eventId", event,
                "templateId", template,
                "periodCode", period,
                "specifiers", specifiers,
                "selections", selections,
                "define", define);
    }

    CatalogStack.Response market(Object body) {
        return post(stack.markets, OPERATIONS, MARKETS_API, body);
    }

    CatalogStack.Response change(UUID market, String action, int expected, Object... more) {
        var body = stack.command("expectedRevision", expected);
        for (int i = 0; i < more.length; i += 2) {
            body.put((String) more[i], more[i + 1]);
        }
        return post(stack.markets, OPERATIONS, MARKETS_API + "/" + market + "/" + action, body);
    }

    CatalogStack.Response read(UUID market) {
        return get(stack.markets, OPERATIONS, MARKETS_API + "/" + market + stack.scopeQuery());
    }

    /** A scheduled soccer fixture of a new league, ready to take markets. */
    record Game(EventFixtures.League league, UUID event) {}

    Game game(EventFixtures events, UUID sport, String code) {
        var league = events.league(sport, code);
        UUID event = events.create(league, "fixture-" + code, Instant.parse("2027-06-01T18:00:00Z"));
        events.move(event, "SCHEDULED");
        return new Game(league, event);
    }
}
