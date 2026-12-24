package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.count;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.EventFixtures.EVENTS_API;
import static com.ebenyra.catalog.EventFixtures.ref;
import static com.ebenyra.catalog.MarketFixtures.MARKETS_API;
import static com.ebenyra.catalog.MarketFixtures.TEMPLATES;
import static com.ebenyra.catalog.MarketFixtures.TYPES;
import static com.ebenyra.catalog.MarketFixtures.binding;
import static com.ebenyra.catalog.MarketFixtures.outcome;
import static com.ebenyra.catalog.MarketFixtures.participant;
import static com.ebenyra.catalog.MarketFixtures.rule;
import static com.ebenyra.catalog.MarketFixtures.specifier;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The manual workflow from sport to selection over the three services, for synthetic game concepts of four sports,
 * each with a semantically invalid counterpart. None of it is a house rule, an offer or a result.
 */
class GameWorkflowIT {

    private static final Instant KICKOFF = Instant.parse("2027-07-01T18:00:00Z");

    private static CatalogStack stack;
    private static SportFixtures sports;
    private static EventFixtures events;
    private static MarketFixtures markets;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        sports = new SportFixtures(stack);
        events = new EventFixtures(stack);
        markets = new MarketFixtures(stack);
    }

    @AfterAll
    static void stop() {
        stack.close();
    }

    private static String code() {
        return "G" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }

    private static Map<String, Object> period(String code, String parent, int ordinal, String clock) {
        return parent == null
                ? Map.of("code", code, "ordinal", ordinal, "clock", clock)
                : Map.of("code", code, "parent", parent, "ordinal", ordinal, "clock", clock);
    }

    private static Map<String, Object> measure(
            String code, String subject, String value, String unit, List<String> periods) {
        return unit == null
                ? Map.of("code", code, "subject", subject, "value", value, "periods", periods)
                : Map.of("code", code, "subject", subject, "value", value, "unit", unit, "periods", periods);
    }

    private static Map<String, Object> sport(String unit, List<?> periods, List<?> eventTypes, List<?> statistics) {
        return Map.of(
                "scoring", Map.of("unit", unit, "value", "COUNT"),
                "periods", periods,
                "eventTypes", eventTypes,
                "statistics", statistics);
    }

    private static Map<String, Object> type(String participants, List<String> outcomes, Object... specifiers) {
        return Map.of(
                "type", Map.of("specifiers", List.of(specifiers), "participants", participants, "outcomes", outcomes));
    }

    private UUID template(
            Map<String, Object> type,
            UUID sport,
            List<String> periods,
            List<String> eventTypes,
            List<String> statistics) {
        String code = code();
        UUID typeId = markets.active(TYPES, code, type);
        return markets.active(TEMPLATES, code, binding(typeId, sport, periods, eventTypes, statistics));
    }

    private String refusedActivation(
            Map<String, Object> type,
            UUID sport,
            List<String> periods,
            List<String> eventTypes,
            List<String> statistics) {
        String code = code();
        UUID typeId = markets.active(TYPES, code, type);
        UUID template = markets.create(TEMPLATES, code, binding(typeId, sport, periods, eventTypes, statistics));
        return markets.activate(TEMPLATES, template, 1).code();
    }

    private CatalogStack.Response define(
            UUID event, UUID template, String period, List<?> specifiers, List<?> selections) {
        return markets.market(markets.marketBody(event, template, period, specifiers, selections, true));
    }

    private static List<?> overUnder() {
        return List.of(outcome("OVER"), outcome("UNDER"));
    }

    private static void defined(CatalogStack.Response response) {
        assertThat(ok(response).body().get("state").asString()).isEqualTo("DEFINED");
    }

    private record Teams(EventFixtures.League league, UUID event) {}

    private Teams teams(Map<String, Object> schema) {
        String code = code();
        UUID sport = sports.active("sports", null, code, schema);
        var league = events.league(sport, code);
        UUID event = events.create(league, code, KICKOFF);
        events.move(event, "SCHEDULED");
        return new Teams(league, event);
    }

    @Test
    void soccerScorersPeriodsAndAlternateTotals() {
        var game = teams(SportFixtures.soccer());
        UUID sport = game.league().sport();
        UUID player = game.league().homePlayer();

        UUID first = template(
                type("PLAYERS", List.of("NONE"), rule("event", "EVENT_TYPE")),
                sport,
                List.of("REGULATION"),
                List.of("GOAL"),
                List.of());
        var goal = List.of(specifier("event", "GOAL"));
        defined(define(game.event(), first, "REGULATION", goal, List.of(participant(player), outcome("NONE"))));
        assertThat(define(
                                game.event(),
                                first,
                                "REGULATION",
                                goal,
                                List.of(participant(game.league().away()), outcome("NONE")))
                        .code())
                .isEqualTo("INVALID_SELECTION");

        UUID total = template(
                type("NONE", List.of("OVER", "UNDER"), rule("line", "DECIMAL", "scale", 2)),
                sport,
                List.of("REGULATION", "H1"),
                List.of(),
                List.of());
        for (String line : List.of("1.5", "2.5", "3.5")) {
            defined(define(game.event(), total, "REGULATION", List.of(specifier("line", line)), overUnder()));
        }
        defined(define(game.event(), total, "H1", List.of(specifier("line", "1.5")), overUnder()));
        assertThat(define(game.event(), total, "H2", List.of(specifier("line", "1.5")), overUnder())
                        .code())
                .isEqualTo("INVALID_PERIOD");

        UUID timed = template(
                type("SIDES", List.of("NONE"), rule("event", "EVENT_TYPE"), rule("window", "ELAPSED_INTERVAL")),
                sport,
                List.of("REGULATION"),
                List.of("GOAL"),
                List.of());
        List<?> sides = List.of(
                participant(game.league().home()), participant(game.league().away()), outcome("NONE"));
        // Before the twentieth minute and the window that starts at it are two markets.
        for (String window : List.of("0,1200", "1200,1260")) {
            defined(define(
                    game.event(),
                    timed,
                    "REGULATION",
                    List.of(specifier("event", "GOAL"), specifier("window", window)),
                    sides));
        }
        assertThat(define(
                                game.event(),
                                timed,
                                "REGULATION",
                                List.of(specifier("event", "CORNERS"), specifier("window", "0,1200")),
                                sides)
                        .code())
                .isEqualTo("INVALID_SPECIFIERS");
    }

    @Test
    void basketballQuartersTeamTotalsAndPlayerPoints() {
        List<String> all = List.of("REGULATION", "Q1", "Q2");
        var game = teams(sport(
                "POINTS",
                List.of(
                        period("REGULATION", null, 1, "ELAPSED"),
                        period("Q1", "REGULATION", 1, "ELAPSED"),
                        period("Q2", "REGULATION", 2, "ELAPSED")),
                List.of(),
                List.of(
                        measure("TEAM_POINTS", "SIDE", "COUNT", "POINTS", all),
                        measure("PLAYER_POINTS", "INDIVIDUAL", "COUNT", "POINTS", all),
                        measure("REBOUNDS", "INDIVIDUAL", "COUNT", "REBOUNDS", all))));
        UUID sport = game.league().sport();

        UUID teamTotal = template(
                type(
                        "NONE",
                        List.of("OVER", "UNDER"),
                        rule("side", "SIDE"),
                        rule("line", "DECIMAL", "scale", 1, "unit", "POINTS")),
                sport,
                List.of("Q1"),
                List.of(),
                List.of("TEAM_POINTS"));
        defined(define(
                game.event(),
                teamTotal,
                "Q1",
                List.of(specifier("side", game.league().home().toString()), specifier("line", "27.5")),
                overUnder()));
        assertThat(define(
                                game.event(),
                                teamTotal,
                                "Q1",
                                List.of(
                                        specifier(
                                                "side",
                                                game.league().homePlayer().toString()),
                                        specifier("line", "27.5")),
                                overUnder())
                        .code())
                .isEqualTo("INVALID_SPECIFIERS");

        var points = type(
                "NONE",
                List.of("OVER", "UNDER"),
                rule("player", "PLAYER"),
                rule("statistic", "STATISTIC"),
                rule("line", "DECIMAL", "scale", 1, "unit", "POINTS"));
        UUID athlete = template(points, sport, List.of("REGULATION"), List.of(), List.of("PLAYER_POINTS"));
        defined(define(
                game.event(),
                athlete,
                "REGULATION",
                List.of(
                        specifier("player", game.league().homePlayer().toString()),
                        specifier("statistic", "PLAYER_POINTS"),
                        specifier("line", "19.5")),
                overUnder()));
        // A line in points cannot count rebounds.
        assertThat(refusedActivation(points, sport, List.of("REGULATION"), List.of(), List.of("REBOUNDS")))
                .isEqualTo("INCOMPATIBLE_DEFINITION");
    }

    @Test
    void tennisSetsAcesAndIndividualSides() {
        String code = code();
        List<String> all = List.of("MATCH", "S1");
        UUID sport = sports.active(
                "sports",
                null,
                code,
                sport(
                        "SETS",
                        List.of(period("MATCH", null, 1, "NONE"), period("S1", "MATCH", 1, "NONE")),
                        List.of(measure("ACE", "INDIVIDUAL", "OCCURRENCE", null, all)),
                        List.of(measure("ACES", "INDIVIDUAL", "COUNT", null, all))));
        UUID one = sports.individual(sport, code + "-A");
        UUID two = sports.individual(sport, code + "-B");
        UUID competition = sports.active("competitions", sport, code, Map.of());
        UUID season = sports.active("seasons", competition, "2027", Map.of("participantIds", List.of(one, two)));
        var body = stack.command(
                "fixtureKey", code,
                "sport", ref(sport),
                "competition", ref(competition),
                "season", ref(season),
                "participants",
                        List.of(
                                Map.of("id", one, "revision", 1, "role", "HOME"),
                                Map.of("id", two, "revision", 1, "role", "AWAY")),
                "scheduledStart", KICKOFF.toString());
        UUID event = UUID.fromString(ok(post(stack.events, OPERATIONS, EVENTS_API, body))
                .body()
                .get("id")
                .asString());
        events.move(event, "SCHEDULED");

        UUID winner = template(type("SIDES", List.of()), sport, List.of("S1"), List.of(), List.of());
        defined(define(event, winner, "S1", List.of(), List.of(participant(one), participant(two))));
        assertThat(define(event, winner, "MATCH", List.of(), List.of(participant(one), participant(two)))
                        .code())
                .isEqualTo("INVALID_PERIOD");

        UUID aces = template(
                type(
                        "NONE",
                        List.of("OVER", "UNDER"),
                        rule("side", "SIDE"),
                        rule("statistic", "STATISTIC"),
                        rule("line", "DECIMAL", "scale", 1)),
                sport,
                List.of("MATCH"),
                List.of(),
                List.of("ACES"));
        defined(define(
                event,
                aces,
                "MATCH",
                List.of(specifier("side", one.toString()), specifier("statistic", "ACES"), specifier("line", "8.5")),
                overUnder()));
        // Tennis has no elapsed clock to put a time window on.
        assertThat(refusedActivation(
                        type("SIDES", List.of("NONE"), rule("window", "ELAPSED_INTERVAL")),
                        sport,
                        List.of("S1"),
                        List.of(),
                        List.of()))
                .isEqualTo("INCOMPATIBLE_DEFINITION");
    }

    @Test
    void americanFootballSignedSpreadsTouchdownsAndYards() {
        List<String> all = List.of("GAME", "Q1");
        var game = teams(sport(
                "POINTS",
                List.of(period("GAME", null, 1, "ELAPSED"), period("Q1", "GAME", 1, "ELAPSED")),
                List.of(measure("TOUCHDOWN", "INDIVIDUAL", "OCCURRENCE", null, all)),
                List.of(measure("RECEIVING_YARDS", "INDIVIDUAL", "COUNT", "YARDS", List.of("GAME")))));
        UUID sport = game.league().sport();

        UUID spread = template(
                type("NONE", List.of("COVER", "NOT_COVER"), rule("side", "SIDE"), rule("line", "DECIMAL", "scale", 1)),
                sport,
                List.of("GAME"),
                List.of(),
                List.of());
        List<?> covers = List.of(outcome("COVER"), outcome("NOT_COVER"));
        List<String> markers = new ArrayList<>();
        // The sign and the side each make another market.
        for (var side : List.of(game.league().home(), game.league().away())) {
            for (String line : List.of("-3.5", "3.5")) {
                var made = define(
                        game.event(),
                        spread,
                        "GAME",
                        List.of(specifier("side", side.toString()), specifier("line", line)),
                        covers);
                markers.add(ok(made).body().get("id").asString());
            }
        }
        assertThat(markers).doesNotHaveDuplicates();
        assertThat(define(game.event(), spread, "GAME", List.of(specifier("line", "-3.5")), covers)
                        .code())
                .isEqualTo("INVALID_SPECIFIERS");

        UUID scorer = template(
                type("PLAYERS", List.of("NONE"), rule("event", "EVENT_TYPE")),
                sport,
                List.of("GAME"),
                List.of("TOUCHDOWN"),
                List.of());
        defined(define(
                game.event(),
                scorer,
                "GAME",
                List.of(specifier("event", "TOUCHDOWN")),
                List.of(participant(game.league().homePlayer()), outcome("NONE"))));

        var yards = type(
                "NONE",
                List.of("OVER", "UNDER"),
                rule("player", "PLAYER"),
                rule("statistic", "STATISTIC"),
                rule("line", "DECIMAL", "scale", 1, "unit", "YARDS"));
        UUID receiving = template(yards, sport, List.of("GAME"), List.of(), List.of("RECEIVING_YARDS"));
        defined(define(
                game.event(),
                receiving,
                "GAME",
                List.of(
                        specifier("player", game.league().homePlayer().toString()),
                        specifier("statistic", "RECEIVING_YARDS"),
                        specifier("line", "64.5")),
                overUnder()));
        assertThat(refusedActivation(yards, sport, List.of("Q1"), List.of(), List.of("RECEIVING_YARDS")))
                .isEqualTo("INCOMPATIBLE_DEFINITION");
    }

    /** Argentina vs Germany, hypothetical: what is live follows the fixture, not its markets, and stays scoped. */
    @Test
    void liveNowFollowsTheSportingStatusAcrossSportsAndNeverTheMarkets() {
        String code = code();
        UUID soccer = sports.active("sports", null, code, SportFixtures.soccer());
        UUID argentina = sports.team(soccer, code + "-ARG");
        UUID germany = sports.team(soccer, code + "-GER");
        UUID friendlies = sports.active("competitions", soccer, code + "-FRIENDLY", Map.of());
        UUID season =
                sports.active("seasons", friendlies, "2027", Map.of("participantIds", List.of(argentina, germany)));
        var match = new EventFixtures.League(soccer, friendlies, season, argentina, null, germany);
        var body = stack.command(
                "fixtureKey", code,
                "sport", ref(soccer),
                "competition", ref(friendlies),
                "season", ref(season),
                "participants",
                        List.of(
                                Map.of("id", argentina, "revision", 1, "role", "HOME"),
                                Map.of("id", germany, "revision", 1, "role", "AWAY")),
                "scheduledStart", KICKOFF.toString());
        UUID event = UUID.fromString(ok(post(stack.events, OPERATIONS, EVENTS_API, body))
                .body()
                .get("id")
                .asString());
        events.move(event, "SCHEDULED");
        var other = events.league(soccer, code + "-L");
        UUID otherSport = sports.active("sports", null, code + "-X", SportFixtures.soccer());
        var elsewhere = events.league(otherSport, code + "-X");
        UUID otherLive = events.create(elsewhere, code + "-x", KICKOFF.minusSeconds(86_400));
        events.move(otherLive, "SCHEDULED", "IN_PROGRESS");

        String bySport = "&view=LIVE&sportId=" + soccer;
        String byLeague = "&view=LIVE&competitionId=" + match.competition();
        assertThat(events.list(bySport)).isEmpty();
        events.move(event, "IN_PROGRESS");

        assertThat(events.list("&view=LIVE")).contains(event, otherLive);
        assertThat(events.list(bySport)).containsExactly(event);
        assertThat(events.list(byLeague)).containsExactly(event);
        assertThat(events.list("&view=LIVE&competitionId=" + other.competition()))
                .isEmpty();
        assertThat(events.list("&view=UPCOMING&sportId=" + soccer)).isEmpty();
        String theirs = EVENTS_API + "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book + bySport;
        assertThat(ok(get(stack.events, OPERATIONS, theirs))
                        .body()
                        .get("events")
                        .size())
                .isZero();

        // Defining and archiving a market changes neither the fixture nor what is live.
        int revision = events.revision(event);
        long facts = EventFixtures.facts(event);
        UUID winner = template(type("SIDES", List.of("DRAW")), soccer, List.of("REGULATION"), List.of(), List.of());
        var made = define(
                event,
                winner,
                "REGULATION",
                List.of(),
                List.of(participant(argentina), participant(germany), outcome("DRAW")));
        UUID market = UUID.fromString(ok(made).body().get("id").asString());
        ok(markets.change(market, "archive", ok(made).body().get("revision").asInt()));
        assertThat(events.revision(event)).isEqualTo(revision);
        assertThat(EventFixtures.facts(event)).isEqualTo(facts);
        assertThat(events.list(bySport)).containsExactly(event);
        assertThat(ok(get(
                                stack.markets,
                                OPERATIONS,
                                MARKETS_API + "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book + "&eventId="
                                        + event))
                        .body()
                        .get("items")
                        .size())
                .isZero();

        events.move(event, "SUSPENDED");
        assertThat(events.list(bySport)).isEmpty();
        events.move(event, "IN_PROGRESS");
        assertThat(events.list(bySport)).containsExactly(event);
        events.move(event, "ENDED");
        assertThat(events.list(bySport)).isEmpty();
        assertThat(EventFixtures.facts(event, "EventInProgress")).isEqualTo(2);
        assertThat(count(
                        "event_lifecycle",
                        "SELECT count(DISTINCT aggregate_version) FROM outbox_event WHERE aggregate_id = ?",
                        event))
                .isEqualTo(events.revision(event));

        // A market stays readable as it was after its references are retired; nothing new is built on them.
        ok(post(
                stack.catalog,
                OPERATIONS,
                SportFixtures.CATALOG + "sports/" + soccer + "/archive",
                stack.command("expectedRevision", 1)));
        assertThat(ok(markets.read(market)).body().get("state").asString()).isEqualTo("ARCHIVED");
    }
}
