package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Checks a fact against the published contract; answers what is wrong, or nothing. */
final class FactContract {

    private final JsonNode producers;

    private FactContract(JsonNode document) {
        this.producers = document.get("producers");
    }

    static FactContract published() throws IOException {
        Path file = Path.of("../../contracts/facts/catalog-facts.v1.json");
        return new FactContract(CatalogStack.JSON.readTree(Files.readString(file)));
    }

    JsonNode producers() {
        return producers;
    }

    /** Every fact that a producer has written to its outbox, against its contract; answers the types seen. */
    Set<String> check(String producer) {
        var seen = new HashSet<String>();
        var problems = new ArrayList<String>();
        try (var connection = CatalogStack.connect(producer.replace('-', '_'), "owner");
                var statement = connection.createStatement();
                var rows = statement.executeQuery(
                        "SELECT event_type, schema_version, aggregate_type, payload::text FROM outbox_event")) {
            while (rows.next()) {
                seen.add(rows.getString(1));
                problems.addAll(problems(
                        producer,
                        rows.getString(1),
                        rows.getInt(2),
                        rows.getString(3),
                        CatalogStack.JSON.readTree(rows.getString(4))));
            }
        } catch (SQLException failed) {
            throw new IllegalStateException(failed);
        }
        assertThat(problems).isEmpty();
        return seen;
    }

    List<String> problems(String producer, String type, int schemaVersion, String aggregateType, JsonNode payload) {
        JsonNode fact = producers.path(producer).path("facts").path(type);
        if (fact.isMissingNode()) {
            return List.of("no contract for " + type + " of " + producer);
        }
        List<String> problems = new ArrayList<>();
        if (fact.get("schemaVersion").asInt() != schemaVersion) {
            problems.add(type + " has schema version " + schemaVersion);
        }
        boolean known = false;
        for (JsonNode allowed : fact.get("aggregateTypes")) {
            known |= allowed.asString().equals(aggregateType);
        }
        if (!known) {
            problems.add(type + " is of aggregate " + aggregateType);
        }
        fact.get("required").propertyNames().forEach(name -> {
            if (!payload.has(name)) {
                problems.add(type + " lacks " + name);
            }
        });
        payload.propertyNames().forEach(name -> {
            JsonNode kind = fact.get("required").has(name)
                    ? fact.get("required").get(name)
                    : fact.get("optional").path(name);
            if (kind.isMissingNode()) {
                problems.add(type + " has the unknown field " + name);
            } else if (!is(kind.asString(), payload.get(name))) {
                problems.add(type + "." + name + " is no " + kind.asString());
            }
        });
        return problems;
    }

    private static boolean is(String kind, JsonNode value) {
        return switch (kind) {
            case "string" -> value.isString();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            case "selections" ->
                value.isArray()
                        && !value.isEmpty()
                        && value.valueStream()
                                .allMatch(selection -> selection.size() == 3
                                        && selection.path("key").isString()
                                        && selection.path("american").isString()
                                        && selection.path("decimal").isString());
            case "uuids" -> value.isArray() && value.valueStream().allMatch(one -> is("uuid", one));
            case "uuid|null" -> value.isNull() || is("uuid", value);
            case "uuid" -> {
                try {
                    yield value.isString()
                            && UUID.fromString(value.asString()).toString().equals(value.asString());
                } catch (IllegalArgumentException malformed) {
                    yield false;
                }
            }
            case "instant" -> {
                try {
                    yield value.isString() && Instant.parse(value.asString()) != null;
                } catch (DateTimeParseException malformed) {
                    yield false;
                }
            }
            default -> false;
        };
    }
}
