package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.sha;

import com.ebenyra.experiencequery.ExperienceQueryApplication;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ConfigurableApplicationContext;

/** S35 over its own database, read as a player of the test book. */
final class ExperienceView {

    static final String PLAYER = "synthetic-player-token";
    static final String OPERATOR = "synthetic-operations-token";
    static final String BOARD_TOKEN = "synthetic-experience-token";
    static final String REALTIME = "synthetic-realtime-token";

    private ExperienceView() {}

    /** The MAIN pricing profile of the tests' book. */
    static final UUID MAIN = UUID.fromString("00000000-0000-4000-8000-00000000000a");

    /** A template that the tests' grouping puts in MAIN for the full game and in GAME_PROPS for a half. */
    static final UUID GROUPED = UUID.fromString("00000000-0000-4000-8000-00000000000b");

    static final UUID GROUPED_SPORT = UUID.fromString("00000000-0000-4000-8000-00000000000c");

    static ConfigurableApplicationContext start(CatalogStack stack, String... extra) {
        String[] base = CatalogStack.arguments(
                "experience_query",
                MarketPublicationIT.WITHOUT_ORM,
                "--EBENYRA_CALLER_PLAYER_SHA256=" + sha(PLAYER),
                "--EBENYRA_CALLER_PLAYER_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATOR),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_REALTIME_SHA256=" + sha(REALTIME),
                "--EBENYRA_CALLER_REALTIME_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_BOARD_TOKEN=" + BOARD_TOKEN,
                "--EBENYRA_EVENTS_TOKEN=" + CatalogStack.CARDS,
                "--EBENYRA_CATALOG_TOKEN=" + CatalogStack.CARDS,
                "--ebenyra.experience.sweep-delay=1h",
                "--EBENYRA_PROJECTION_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_PROJECTION_MAIN_PROFILES=" + stack.tenant + "/" + stack.book + "/" + MAIN,
                "--ebenyra.experience.grouping.version=3",
                "--ebenyra.experience.grouping.markets[0].sport-id=" + GROUPED_SPORT,
                "--ebenyra.experience.grouping.markets[0].template-id=" + GROUPED,
                "--ebenyra.experience.grouping.markets[0].template-revision=1",
                "--ebenyra.experience.grouping.markets[0].period-code=REGULATION",
                "--ebenyra.experience.grouping.markets[0].group=MAIN",
                "--ebenyra.experience.grouping.markets[1].sport-id=" + GROUPED_SPORT,
                "--ebenyra.experience.grouping.markets[1].template-id=" + GROUPED,
                "--ebenyra.experience.grouping.markets[1].template-revision=1",
                "--ebenyra.experience.grouping.markets[1].period-code=HALF_1",
                "--ebenyra.experience.grouping.markets[1].group=GAME_PROPS",
                "--ebenyra.experience.grouping.markets[2].sport-id=" + GROUPED_SPORT,
                "--ebenyra.experience.grouping.markets[2].template-id=" + GROUPED,
                "--ebenyra.experience.grouping.markets[2].template-revision=1",
                "--ebenyra.experience.grouping.markets[2].period-code=QUARTER_1",
                "--ebenyra.experience.grouping.markets[2].group=PLAYER_PROPS");
        // Given twice, an argument is read as both values joined, so the unreachable owner is only a default.
        var given = new java.util.ArrayList<>(java.util.Arrays.asList(extra));
        boolean ownPort = given.stream().anyMatch(argument -> argument.startsWith("--server.port="));
        String[] kept = java.util.Arrays.stream(base)
                .filter(argument -> !ownPort || !argument.startsWith("--server.port="))
                .toArray(String[]::new);
        if (given.stream().noneMatch(argument -> argument.startsWith("--EBENYRA_BOARD_URL="))) {
            given.add("--EBENYRA_BOARD_URL=http://127.0.0.1:1");
        }
        for (String owner : List.of("EVENTS", "CATALOG")) {
            if (given.stream().noneMatch(argument -> argument.startsWith("--EBENYRA_" + owner + "_URL="))) {
                // The stack's own owners, so that real events get their cards.
                given.add("--EBENYRA_" + owner + "_URL="
                        + CatalogStack.url("EVENTS".equals(owner) ? stack.events : stack.catalog));
            }
        }
        return ExperienceQueryApplication.builder()
                .run(java.util.stream.Stream.concat(java.util.Arrays.stream(kept), given.stream())
                        .toArray(String[]::new));
    }

    static List<String> events(ConfigurableApplicationContext experience, CatalogStack stack) {
        return ok(get(experience, PLAYER, "/v1/events" + stack.scopeQuery() + "&limit=50"))
                .body()
                .get("data")
                .valueStream()
                .map(card -> card.get("eventId").asString())
                .toList();
    }

    static CatalogStack.Response markets(ConfigurableApplicationContext experience, CatalogStack stack, UUID event) {
        return get(experience, PLAYER, "/v1/events/" + event + "/markets" + stack.scopeQuery());
    }
}
