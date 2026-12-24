package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.count;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** A synthetic league in the catalog, and the calls of the fixture API. */
final class EventFixtures {

    static final String EVENTS_API = "/internal/v1/events";

    /** One competition with its season and two teams, each with one player. */
    record League(UUID sport, UUID competition, UUID season, UUID home, UUID homePlayer, UUID away) {}

    private final CatalogStack stack;
    private final SportFixtures sports;

    EventFixtures(CatalogStack stack) {
        this.stack = stack;
        this.sports = new SportFixtures(stack);
    }

    UUID sport(String code) {
        return sports.active("sports", null, code, SportFixtures.soccer());
    }

    League league(UUID sport, String code) {
        UUID player = sports.individual(sport, code + "-P1");
        UUID home = sports.team(sport, code + "-HOME", player);
        UUID away = sports.team(sport, code + "-AWAY");
        UUID competition = sports.active("competitions", sport, code, Map.of());
        UUID season = sports.active("seasons", competition, "2026", Map.of("participantIds", List.of(home, away)));
        return new League(sport, competition, season, home, player, away);
    }

    static Map<String, Object> ref(UUID id) {
        return Map.of("id", id, "revision", 1);
    }

    Map<String, Object> createBody(League league, String key, Instant start) {
        return stack.command(
                "fixtureKey", key,
                "sport", ref(league.sport()),
                "competition", ref(league.competition()),
                "season", ref(league.season()),
                "participants",
                        List.of(
                                Map.of(
                                        "id",
                                        league.home(),
                                        "revision",
                                        1,
                                        "role",
                                        "HOME",
                                        "roster",
                                        List.of(ref(league.homePlayer()))),
                                Map.of("id", league.away(), "revision", 1, "role", "AWAY")),
                "scheduledStart", start.toString());
    }

    UUID create(League league, String key, Instant start) {
        return UUID.fromString(ok(post(stack.events, OPERATIONS, EVENTS_API, createBody(league, key, start)))
                .body()
                .get("id")
                .asString());
    }

    CatalogStack.Response read(UUID id, String more) {
        return get(stack.events, OPERATIONS, EVENTS_API + "/" + id + stack.scopeQuery() + more);
    }

    int revision(UUID id) {
        return ok(read(id, "")).body().get("revision").asInt();
    }

    CatalogStack.Response status(UUID id, int expected, String status) {
        return post(
                stack.events,
                OPERATIONS,
                EVENTS_API + "/" + id + "/status",
                stack.command("expectedRevision", expected, "status", status));
    }

    void move(UUID id, String... statuses) {
        for (String status : statuses) {
            ok(status(id, revision(id), status));
        }
    }

    CatalogStack.Response reschedule(UUID id, int expected, Instant start) {
        return post(
                stack.events,
                OPERATIONS,
                EVENTS_API + "/" + id + "/schedule",
                stack.command("expectedRevision", expected, "scheduledStart", start.toString()));
    }

    CatalogStack.Response relate(String type, UUID source, UUID target) {
        return post(
                stack.events,
                OPERATIONS,
                "/internal/v1/event-relationships",
                stack.command(
                        "type", type,
                        "sourceId", source,
                        "expectedSourceRevision", revision(source),
                        "targetId", target,
                        "expectedTargetRevision", revision(target)));
    }

    /** The identities of a list, in its order. */
    List<UUID> list(String query) {
        List<UUID> ids = new ArrayList<>();
        ok(get(stack.events, OPERATIONS, EVENTS_API + stack.scopeQuery() + query))
                .body()
                .get("events")
                .forEach(event -> ids.add(UUID.fromString(event.get("id").asString())));
        return ids;
    }

    static long facts(UUID event) {
        return count("event_lifecycle", "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?", event);
    }

    static long facts(UUID event, String type) {
        return count(
                "event_lifecycle",
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = ?",
                event,
                type);
    }

    static List<String> texts(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.get(field).asString()));
        return values;
    }
}
