package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Synthetic sports and the calls that make catalog entries usable. None of it is a house rule. */
final class SportFixtures {

    static final String CATALOG = "/internal/v1/catalog/";

    private final CatalogStack stack;

    SportFixtures(CatalogStack stack) {
        this.stack = stack;
    }

    static Map<String, Object> soccer() {
        return Map.of(
                "scoring", Map.of("unit", "GOALS", "value", "COUNT"),
                "periods",
                        List.of(
                                Map.of("code", "REGULATION", "ordinal", 1, "clock", "ELAPSED"),
                                Map.of("code", "H1", "parent", "REGULATION", "ordinal", 1, "clock", "ELAPSED"),
                                Map.of("code", "H2", "parent", "REGULATION", "ordinal", 2, "clock", "ELAPSED")),
                "eventTypes",
                        List.of(Map.of(
                                "code", "GOAL",
                                "subject", "SIDE",
                                "value", "OCCURRENCE",
                                "periods", List.of("REGULATION", "H1", "H2"))),
                "statistics", List.of(Map.of("code", "CORNERS", "subject", "EVENT", "value", "COUNT")));
    }

    UUID create(String collection, UUID parent, String code, Object definition) {
        var body = stack.command("code", code, "name", code, "definition", definition);
        if (parent != null) {
            body.put("parentId", parent);
        }
        return UUID.fromString(ok(post(stack.catalog, OPERATIONS, CATALOG + collection, body))
                .body()
                .get("entry")
                .get("id")
                .asString());
    }

    CatalogStack.Response activate(String collection, UUID id, int revision) {
        return post(
                stack.catalog,
                OPERATIONS,
                CATALOG + collection + "/" + id + "/revisions/" + revision + "/activation",
                stack.command());
    }

    UUID active(String collection, UUID parent, String code, Object definition) {
        UUID id = create(collection, parent, code, definition);
        ok(activate(collection, id, 1));
        return id;
    }

    UUID team(UUID sport, String code, UUID... roster) {
        return active("participants", sport, code, Map.of("type", "TEAM", "rosterIds", List.of(roster)));
    }

    UUID individual(UUID sport, String code) {
        return active("participants", sport, code, Map.of("type", "INDIVIDUAL"));
    }
}
