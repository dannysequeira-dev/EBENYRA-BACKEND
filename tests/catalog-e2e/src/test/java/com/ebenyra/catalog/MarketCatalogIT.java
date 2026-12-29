package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.EVENTS;
import static com.ebenyra.catalog.CatalogStack.MARKET_READER;
import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.asOwner;
import static com.ebenyra.catalog.CatalogStack.count;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.MarketFixtures.MARKETS_API;
import static com.ebenyra.catalog.MarketFixtures.TEMPLATES;
import static com.ebenyra.catalog.MarketFixtures.TYPES;
import static com.ebenyra.catalog.MarketFixtures.binding;
import static com.ebenyra.catalog.MarketFixtures.outcome;
import static com.ebenyra.catalog.MarketFixtures.participant;
import static com.ebenyra.catalog.MarketFixtures.rule;
import static com.ebenyra.catalog.MarketFixtures.specifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** S10 over HTTP and PostgreSQL, with the catalog and fixtures of their real owners. */
class MarketCatalogIT {

    private static CatalogStack stack;
    private static MarketFixtures markets;
    private static EventFixtures events;

    private MarketFixtures.Game game;
    private UUID sport;
    private UUID totalType;
    private UUID totals;
    private UUID windows;
    private String code;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        markets = new MarketFixtures(stack);
        events = new EventFixtures(stack);
    }

    @AfterAll
    static void stop() {
        stack.close();
    }

    @BeforeEach
    void define() {
        code = "M" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        sport = events.sport(code);
        game = markets.game(events, sport, code);
        totalType = markets.active(TYPES, code + "-TOTAL", MarketFixtures.total());
        totals = markets.active(
                TEMPLATES,
                code + "-TOTAL",
                binding(totalType, sport, List.of("REGULATION", "H1"), List.of(), List.of()));
        UUID windowType = markets.active(TYPES, code + "-FIRST", MarketFixtures.firstScorerInWindow());
        windows = markets.active(
                TEMPLATES,
                code + "-FIRST",
                binding(windowType, sport, List.of("REGULATION"), List.of("GOAL"), List.of()));
    }

    private Map<String, Object> total(String line, boolean define) {
        return markets.marketBody(
                game.event(),
                totals,
                "REGULATION",
                List.of(specifier("line", line)),
                List.of(outcome("OVER"), outcome("UNDER")),
                define);
    }

    private static UUID id(CatalogStack.Response response) {
        return UUID.fromString(ok(response).body().get("id").asString());
    }

    private static long facts(UUID aggregate, String type) {
        return count(
                "market_catalog",
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = ?",
                aggregate,
                type);
    }

    private static long selectionFacts(UUID market) {
        return count(
                "market_catalog",
                "SELECT count(*) FROM outbox_event WHERE event_type = 'SelectionDefined' AND payload ->> 'marketId' = ?",
                market.toString());
    }

    /** The facts of a market and of its selections. */
    private static long allFacts(UUID market) {
        return count(
                "market_catalog",
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? OR payload ->> 'marketId' = ?",
                market,
                market.toString());
    }

    @Test
    void aDefinedMarketStatesItsConditionsSelectionsAndPinnedRevisions() {
        var body = markets.marketBody(
                game.event(),
                windows,
                "REGULATION",
                List.of(specifier("window", "0,900"), specifier("event", "GOAL")),
                List.of(
                        participant(game.league().home()),
                        participant(game.league().away()),
                        outcome("NONE")),
                true);
        var made = ok(markets.market(body)).body();
        UUID market = UUID.fromString(made.get("id").asString());

        assertThat(made.get("state").asString()).isEqualTo("DEFINED");
        assertThat(made.get("ruleResolvable").asBoolean()).isFalse();
        assertThat(made.get("selections").size()).isEqualTo(3);
        assertThat(made.get("specifiers").get(0).get("name").asString()).isEqualTo("event");
        assertThat(made.get("sport").get("id").asString()).isEqualTo(sport.toString());
        assertThat(ok(markets.read(market)).body()).isEqualTo(made);
        assertThat(facts(market, "MarketDefined")).isOne();
        assertThat(selectionFacts(market)).isEqualTo(3);
        assertThat(facts(windows, "MarketTemplateChanged")).isOne();
        // The same command answers the same and writes nothing again.
        assertThat(ok(markets.market(body)).body()).isEqualTo(made);
        assertThat(selectionFacts(market)).isEqualTo(3);
        assertThat(count("market_catalog", "SELECT count(*) FROM market WHERE event_id = ?", game.event()))
                .isOne();
    }

    @Test
    void equalNumbersAreOneMarketAndOtherLinesAreOthers() {
        UUID first = id(markets.market(total("2.50", true)));
        assertThat(ok(markets.read(first))
                        .body()
                        .get("specifiers")
                        .get(0)
                        .get("value")
                        .asString())
                .isEqualTo("2.5");
        for (String same : List.of("2.5", "2.500", "002.5")) {
            assertThat(markets.market(total(same, true)).code()).as(same).isEqualTo("MARKET_ALREADY_EXISTS");
        }
        id(markets.market(total("3.5", true)));
        id(markets.market(total("-2.5", true)));
        UUID zero = id(markets.market(total("0", true)));
        assertThat(markets.market(total("-0.00", true)).code()).isEqualTo("MARKET_ALREADY_EXISTS");
        assertThat(ok(markets.read(zero))
                        .body()
                        .get("specifiers")
                        .get(0)
                        .get("value")
                        .asString())
                .isEqualTo("0");
        var halfTime = total("2.5", true);
        halfTime.put("periodCode", "H1");
        id(markets.market(halfTime));
        var page = ok(get(
                        stack.markets,
                        OPERATIONS,
                        MARKETS_API + stack.scopeQuery() + "&eventId=" + game.event() + "&limit=4"))
                .body();
        assertThat(page.get("items").size()).isEqualTo(4);
        assertThat(page.get("next").isNull()).isFalse();
    }

    @Test
    void aSecondTemplateCannotChangeWhatAnIdentityMeans() {
        id(markets.market(total("1.5", true)));
        UUID other = markets.active(
                TEMPLATES, code + "-OTHER", binding(totalType, sport, List.of("REGULATION"), List.of(), List.of()));
        var body = total("1.5", true);
        body.put("templateId", other);
        assertThat(markets.market(body).code()).isEqualTo("MARKET_KEY_CONFLICT");
    }

    @Test
    void concurrentCreationsOfOneIdentityLeaveOneMarket() {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<CatalogStack.Response>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var body = total("4.5", true);
                calls.add(CompletableFuture.supplyAsync(() -> markets.market(body), pool));
            }
            var answers = calls.stream().map(CompletableFuture::join).toList();
            assertThat(answers).filteredOn(answer -> answer.status() == 200).hasSize(1);
            assertThat(answers)
                    .filteredOn(answer -> answer.status() == 409)
                    .hasSize(7)
                    .allMatch(answer -> answer.code().equals("MARKET_ALREADY_EXISTS"));

            var repeated = total("5.5", false);
            List<CompletableFuture<CatalogStack.Response>> repeats = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                repeats.add(CompletableFuture.supplyAsync(() -> markets.market(repeated), pool));
            }
            assertThat(repeats.stream().map(call -> id(call.join())).distinct()).hasSize(1);
        }
        assertThat(count("market_catalog", "SELECT count(*) FROM market WHERE event_id = ?", game.event()))
                .isEqualTo(2);
    }

    @Test
    void aDraftTakesSelectionsAndIsDefinedOnlyWhenComplete() {
        var body = total("6.5", false);
        body.put("selections", List.of(outcome("OVER")));
        UUID market = id(markets.market(body));
        assertThat(markets.change(market, "definition", 1).code()).isEqualTo("INCOMPLETE_MARKET");
        assertThat(markets.change(market, "selections", 1, "selections", List.of(outcome("OVER")))
                        .code())
                .isEqualTo("INVALID_SELECTION");
        ok(markets.change(market, "selections", 1, "selections", List.of(outcome("UNDER"))));
        assertThat(markets.change(market, "definition", 1).code()).isEqualTo("STALE_REVISION");
        assertThat(ok(markets.change(market, "definition", 2))
                        .body()
                        .get("state")
                        .asString())
                .isEqualTo("DEFINED");
        assertThat(markets.change(market, "selections", 3, "selections", List.of(outcome("OVER")))
                        .code())
                .isEqualTo("NOT_DRAFT");
        assertThat(facts(market, "MarketDefined")).isOne();
        assertThat(selectionFacts(market)).isEqualTo(2);
        assertThat(ok(markets.change(market, "archive", 3)).body().get("state").asString())
                .isEqualTo("ARCHIVED");

        // A complete market is required at once when definition is asked for.
        var incomplete = total("7.5", true);
        incomplete.put("selections", List.of(outcome("OVER")));
        assertThat(markets.market(incomplete).code()).isEqualTo("INCOMPLETE_MARKET");
    }

    @Test
    void conditionsAndSelectionsOutsideTheSchemaAreRefused() {
        for (List<?> specifiers : List.of(
                List.of(),
                List.of(specifier("line", "2.555")),
                List.of(specifier("line", "1e3")),
                List.of(specifier("line", "NaN")),
                List.of(specifier("line", 2.5)),
                List.of(specifier("line", "1"), specifier("line", "2")),
                List.of(specifier("line", "1"), specifier("extra", "2")))) {
            var body = total("1", true);
            body.put("specifiers", specifiers);
            assertThat(markets.market(body).code()).as(specifiers.toString()).isEqualTo("INVALID_SPECIFIERS");
        }
        for (String window : List.of("900,0", "0,0", "0, 900", "0,999999", "-1,5")) {
            var body = markets.marketBody(
                    game.event(),
                    windows,
                    "REGULATION",
                    List.of(specifier("event", "GOAL"), specifier("window", window)),
                    List.of(),
                    false);
            assertThat(markets.market(body).code()).as(window).isEqualTo("INVALID_SPECIFIERS");
        }
        for (List<?> selections : List.of(
                List.of(outcome("DRAW")),
                List.of(participant(game.league().homePlayer())),
                List.of(participant(UUID.randomUUID())))) {
            var body = total("1", false);
            body.put("selections", selections);
            assertThat(markets.market(body).code()).as(selections.toString()).isEqualTo("INVALID_SELECTION");
        }
        var period = total("1", true);
        period.put("periodCode", "H2");
        assertThat(markets.market(period).code()).isEqualTo("INVALID_PERIOD");
        var nothing = total("1", true);
        nothing.put("eventId", UUID.randomUUID());
        assertThat(markets.market(nothing).code()).isEqualTo("UNUSABLE_REFERENCE");
    }

    @Test
    void onlyUsableReferencesTakeAMarket() {
        var otherSport = events.sport(code + "-B");
        var otherGame = markets.game(events, otherSport, code + "-B");
        var mismatched = total("1", true);
        mismatched.put("eventId", otherGame.event());
        mismatched.put("selections", List.of());
        mismatched.put("define", false);
        assertThat(markets.market(mismatched).code()).isEqualTo("INCOMPATIBLE_REFERENCE");

        UUID draft = id(markets.market(total("8.5", false)));
        events.move(game.event(), "CANCELLED");
        assertThat(markets.market(total("9.5", true)).code()).isEqualTo("FIXTURE_NOT_DEFINABLE");
        assertThat(markets.change(draft, "definition", 1).code()).isEqualTo("FIXTURE_NOT_DEFINABLE");

        ok(post(
                stack.markets,
                OPERATIONS,
                TEMPLATES + "/" + totals + "/archive",
                stack.command("expectedRevision", 1)));
        assertThat(facts(totals, "MarketTemplateChanged")).isEqualTo(2);
        assertThat(markets.market(total("10.5", true)).code()).isEqualTo("UNUSABLE_REFERENCE");
    }

    @Test
    void aLiveFixtureKeepsTakingMarketsOfItsPinnedSportRevision() {
        events.move(game.event(), "IN_PROGRESS");
        var body = total("33.5", false);
        body.put("selections", List.of(outcome("OVER")));
        UUID draft = id(markets.market(body));

        String path = SportFixtures.CATALOG + "sports/" + sport;
        var sports = new SportFixtures(stack);
        ok(post(
                stack.catalog,
                OPERATIONS,
                path + "/revisions",
                stack.command("expectedRevision", 1, "name", "Second schema", "definition", SportFixtures.soccer())));
        ok(sports.activate("sports", sport, 2));

        // The old template, fixture and market still agree on revision 1.
        UUID defined = id(markets.market(total("34.5", true)));
        assertThat(ok(markets.read(defined)).body().get("sport").get("revision").asInt())
                .isOne();
        ok(markets.change(draft, "selections", 1, "selections", List.of(outcome("UNDER"))));
        assertThat(ok(markets.change(draft, "definition", 2))
                        .body()
                        .get("state")
                        .asString())
                .isEqualTo("DEFINED");

        // A new template or fixture must still bind the current sport revision.
        UUID late = markets.create(
                TEMPLATES, unique(), binding(totalType, sport, List.of("REGULATION"), List.of(), List.of()));
        assertThat(markets.activate(TEMPLATES, late, 1).code()).isEqualTo("UNUSABLE_REFERENCE");
        var stale = events.createBody(game.league(), unique(), java.time.Instant.parse("2027-06-01T18:00:00Z"));
        assertThat(post(stack.events, OPERATIONS, EventFixtures.EVENTS_API, stale)
                        .code())
                .isEqualTo("UNUSABLE_REFERENCE");

        // Supersession is not archival: an archived sport still refuses new market work.
        ok(post(stack.catalog, OPERATIONS, path + "/archive", stack.command("expectedRevision", 2)));
        assertThat(markets.market(total("35.5", true)).code()).isEqualTo("UNUSABLE_REFERENCE");
    }

    @Test
    void aTemplateMustFitItsSport() {
        for (var content : List.of(
                binding(totalType, sport, List.of("H9"), List.of(), List.of()),
                binding(totalType, sport, List.of("H1"), List.of("TOUCHDOWN"), List.of()),
                binding(totalType, sport, List.of("H1"), List.of(), List.of("ACES")))) {
            UUID template = markets.create(
                    TEMPLATES,
                    "X" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT),
                    content);
            assertThat(markets.activate(TEMPLATES, template, 1).code()).isEqualTo("INCOMPATIBLE_DEFINITION");
        }
        UUID draftType = markets.create(TYPES, code + "-DRAFT", MarketFixtures.total());
        UUID onDraft = markets.create(
                TEMPLATES, code + "-ONDRAFT", binding(draftType, sport, List.of("H1"), List.of(), List.of()));
        assertThat(markets.activate(TEMPLATES, onDraft, 1).code()).isEqualTo("UNUSABLE_REFERENCE");
        var listed = ok(get(
                        stack.markets,
                        OPERATIONS,
                        TEMPLATES + stack.scopeQuery() + "&sportId=" + sport + "&periodCode=H1"))
                .body()
                .get("items");
        assertThat(listed.size()).isOne();
        assertThat(listed.get(0).get("id").asString()).isEqualTo(totals.toString());
    }

    @Test
    void anOwnerThatGivesNoAnswerStopsTheCommand() {
        try (var cut = stack.startMarkets(CatalogStack.url(stack.catalog), "http://localhost:1")) {
            var answer = post(cut, OPERATIONS, MARKETS_API, total("11.5", true));
            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.code()).isEqualTo("EVENTS_UNAVAILABLE");
        }
        assertThat(count("market_catalog", "SELECT count(*) FROM market WHERE event_id = ?", game.event()))
                .isZero();
    }

    @Test
    void credentialsAndTenantsBoundWhatIsSeenAndWritten() {
        UUID market = id(markets.market(total("12.5", true)));
        String path = MARKETS_API + "/" + market + stack.scopeQuery();
        assertThat(get(stack.markets, null, path).status()).isEqualTo(401);
        assertThat(get(stack.markets, EVENTS, path).status()).isEqualTo(401);
        assertThat(get(
                                stack.markets,
                                OPERATIONS,
                                MARKETS_API + "/" + market + "?tenantId=" + UUID.randomUUID() + "&bookId=" + stack.book)
                        .status())
                .isEqualTo(403);
        String theirs = "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book;
        for (String other : List.of(
                MARKETS_API + "/" + market + theirs,
                TEMPLATES + "/" + totals + theirs,
                TYPES + "/" + totalType + theirs)) {
            assertThat(get(stack.markets, OPERATIONS, other).status()).as(other).isEqualTo(404);
        }
        var foreign = total("13.5", true);
        foreign.put("tenantId", stack.otherTenant);
        assertThat(markets.market(foreign).status()).isEqualTo(404);
    }

    @Test
    void aTemplateCannotLeaveOpenWhichMeasureOrPeriodAMarketMeans() {
        var two = new java.util.LinkedHashMap<>(SportFixtures.soccer());
        two.put(
                "statistics",
                List.of(
                        Map.of("code", "CORNERS", "subject", "EVENT", "value", "COUNT"),
                        Map.of("code", "CARDS", "subject", "EVENT", "value", "COUNT")));
        UUID both = new SportFixtures(stack).active("sports", null, unique(), two);
        for (var content : List.of(
                // Two statistics and no specifier that says which.
                binding(totalType, both, List.of("REGULATION"), List.of(), List.of("CORNERS", "CARDS")),
                // A statistic without listed periods is one of the whole contest only.
                binding(totalType, sport, List.of("H1"), List.of(), List.of("CORNERS")))) {
            UUID template = markets.create(TEMPLATES, unique(), content);
            assertThat(markets.activate(TEMPLATES, template, 1).code()).isEqualTo("INCOMPATIBLE_DEFINITION");
        }
        // An optional specifier may be left out, so it tells nothing apart.
        UUID optional = markets.active(
                TYPES,
                unique(),
                Map.of(
                        "type",
                        Map.of(
                                "specifiers",
                                List.of(
                                        rule("line", "DECIMAL", "scale", 2),
                                        Map.of("name", "statistic", "kind", "STATISTIC", "required", false)),
                                "participants",
                                "NONE",
                                "outcomes",
                                List.of("OVER", "UNDER"))));
        UUID open = markets.create(
                TEMPLATES,
                unique(),
                binding(optional, both, List.of("REGULATION"), List.of(), List.of("CORNERS", "CARDS")));
        assertThat(markets.activate(TEMPLATES, open, 1).code()).isEqualTo("INCOMPATIBLE_DEFINITION");
        // A unit with no statistic would be compared with nothing.
        UUID goals = markets.active(
                TYPES,
                unique(),
                Map.of(
                        "type",
                        Map.of(
                                "specifiers",
                                List.of(rule("line", "DECIMAL", "scale", 2, "unit", "GOALS")),
                                "participants",
                                "NONE",
                                "outcomes",
                                List.of("OVER", "UNDER"))));
        UUID unmeasured =
                markets.create(TEMPLATES, unique(), binding(goals, sport, List.of("REGULATION"), List.of(), List.of()));
        assertThat(markets.activate(TEMPLATES, unmeasured, 1).code()).isEqualTo("INCOMPATIBLE_DEFINITION");
        UUID whole = markets.create(
                TEMPLATES, unique(), binding(totalType, sport, List.of("REGULATION"), List.of(), List.of("CORNERS")));
        ok(markets.activate(TEMPLATES, whole, 1));
    }

    @Test
    void aMarketKeepsWhoChangedItAndWhyAndDefinitionsCanBeFoundAgain() {
        var body = total("9.5", false);
        body.put("reason", "first draft");
        UUID market = UUID.fromString(ok(markets.market(body)).body().get("id").asString());
        ok(markets.change(market, "archive", 1, "reason", "wrong line"));
        String path = MarketFixtures.MARKETS_API + "/" + market + "/history" + stack.scopeQuery();
        var first = ok(get(stack.markets, MARKET_READER, path + "&limit=1")).body();
        assertThat(first.get("entries").get(0).get("reason").asString()).isEqualTo("first draft");
        assertThat(first.get("entries").get(0).get("state").asString()).isEqualTo("DRAFT");
        assertThat(first.get("next").asInt()).isOne();
        var rest = ok(get(stack.markets, MARKET_READER, path + "&after=1")).body();
        assertThat(rest.get("entries")).hasSize(1);
        assertThat(rest.get("entries").get(0).get("state").asString()).isEqualTo("ARCHIVED");
        assertThat(rest.get("entries").get(0).get("reason").asString()).isEqualTo("wrong line");
        assertThat(rest.get("entries").get(0).get("actor").asString()).isEqualTo("operations");

        // A draft type and a draft template are found again, and only by their tenant.
        String code = unique();
        UUID draftType = markets.create(TYPES, code, MarketFixtures.total());
        UUID draft = markets.create(
                TEMPLATES, unique(), binding(totalType, sport, List.of("REGULATION"), List.of(), List.of()));
        for (var found : List.of(Map.entry(TYPES, draftType), Map.entry(TEMPLATES, draft))) {
            var page = ok(get(stack.markets, MARKET_READER, found.getKey() + stack.scopeQuery() + "&limit=100"))
                    .body();
            assertThat(page.toString()).contains(found.getValue().toString(), "DRAFT");
            assertThat(ok(get(
                                    stack.markets,
                                    OPERATIONS,
                                    found.getKey() + "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book))
                            .body()
                            .toString())
                    .doesNotContain(found.getValue().toString());
        }
    }

    private static String unique() {
        return "U" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
    }

    @Test
    void anotherMeaningOfATakenIdentityIsToldApartAlsoUnderARace() {
        UUID other = markets.active(
                TEMPLATES, unique(), binding(totalType, sport, List.of("REGULATION"), List.of(), List.of()));
        for (int round = 0; round < 3; round++) {
            String line = round + ".5";
            List<Map<String, Object>> bodies = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var body = total(line, true);
                body.put("templateId", i % 2 == 0 ? totals : other);
                bodies.add(body);
            }
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var calls = bodies.stream()
                        .map(body -> CompletableFuture.supplyAsync(() -> markets.market(body), pool))
                        .toList();
                var answers = calls.stream().map(CompletableFuture::join).toList();
                var made = answers.stream()
                        .filter(answer -> answer.status() == 200)
                        .toList();
                assertThat(made).hasSize(1);
                String winner = made.getFirst().body().get("template").get("id").asString();
                for (int i = 0; i < 8; i++) {
                    if (answers.get(i).status() != 200) {
                        assertThat(answers.get(i).code())
                                .isEqualTo(
                                        bodies.get(i)
                                                        .get("templateId")
                                                        .toString()
                                                        .equals(winner)
                                                ? "MARKET_ALREADY_EXISTS"
                                                : "MARKET_KEY_CONFLICT");
                    }
                }
            }
        }
    }

    private CatalogStack.Response definition(String path, Object... more) {
        var body = stack.command();
        for (int i = 0; i < more.length; i += 2) {
            body.put((String) more[i], more[i + 1]);
        }
        return post(stack.markets, OPERATIONS, path, body);
    }

    @Test
    void revisionsAreNewMeaningsAndOldMarketsKeepTheirs() {
        id(markets.market(total("15.5", true)));
        var content = binding(totalType, sport, List.of("REGULATION", "H1"), List.of(), List.of());
        String revisions = TEMPLATES + "/" + totals + "/revisions";
        ok(definition(revisions, "expectedRevision", 1, "name", "second", "content", content));
        assertThat(definition(revisions, "expectedRevision", 1, "name", "late", "content", content)
                        .code())
                .isEqualTo("STALE_REVISION");
        // A draft changes nothing: the first revision still takes markets.
        id(markets.market(total("16.5", true)));
        ok(markets.activate(TEMPLATES, totals, 2));
        assertThat(markets.market(total("15.5", true)).code()).isEqualTo("MARKET_KEY_CONFLICT");
        assertThat(ok(markets.market(total("17.5", true)))
                        .body()
                        .get("template")
                        .get("revision")
                        .asInt())
                .isEqualTo(2);
        var first = ok(get(stack.markets, OPERATIONS, TEMPLATES + "/" + totals + stack.scopeQuery() + "&revision=1"))
                .body();
        assertThat(first.get("state").asString()).isEqualTo("ACTIVE");

        // A superseded type revision takes no new template, and a template keeps the one it pinned.
        String typeRevisions = TYPES + "/" + totalType + "/revisions";
        ok(definition(typeRevisions, "expectedRevision", 1, "name", "second", "content", MarketFixtures.total()));
        ok(markets.activate(TYPES, totalType, 2));
        id(markets.market(total("18.5", true)));
        UUID late = markets.create(TEMPLATES, unique(), binding(totalType, sport, List.of("H1"), List.of(), List.of()));
        assertThat(markets.activate(TEMPLATES, late, 1).code()).isEqualTo("UNUSABLE_REFERENCE");
    }

    @Test
    void aKeyAnswersForOneCommandOnlyAndARepeatWritesNothing() {
        var body = total("19.5", false);
        body.put("selections", List.of(outcome("OVER")));
        UUID market = id(markets.market(body));
        var altered = new java.util.LinkedHashMap<>(body);
        altered.put("periodCode", "H1");
        assertThat(markets.market(altered).code()).isEqualTo("IDEMPOTENCY_CONFLICT");

        String path = MARKETS_API + "/" + market;
        Map<String, Object> select = stack.command("expectedRevision", 1, "selections", List.of(outcome("UNDER")));
        Map<String, Object> define = stack.command("expectedRevision", 2);
        Map<String, Object> archive = stack.command("expectedRevision", 3);
        for (var step : List.of(
                Map.entry("/selections", select), Map.entry("/definition", define), Map.entry("/archive", archive))) {
            var done = ok(post(stack.markets, OPERATIONS, path + step.getKey(), step.getValue()));
            long written = allFacts(market);
            assertThat(ok(post(stack.markets, OPERATIONS, path + step.getKey(), step.getValue()))
                            .body())
                    .isEqualTo(done.body());
            assertThat(allFacts(market)).isEqualTo(written);
            var changed = new java.util.LinkedHashMap<>(step.getValue());
            changed.put("reason", "another reason");
            assertThat(post(stack.markets, OPERATIONS, path + step.getKey(), changed)
                            .code())
                    .isEqualTo("IDEMPOTENCY_CONFLICT");
        }
        // An archived market keeps its identity.
        assertThat(markets.market(total("19.5", true)).code()).isEqualTo("MARKET_ALREADY_EXISTS");

        UUID template =
                markets.create(TEMPLATES, unique(), binding(totalType, sport, List.of("H1"), List.of(), List.of()));
        Map<String, Object> activation = stack.command();
        String activate = TEMPLATES + "/" + template + "/revisions/1/activation";
        var activated = ok(post(stack.markets, OPERATIONS, activate, activation));
        assertThat(ok(post(stack.markets, OPERATIONS, activate, activation)).body())
                .isEqualTo(activated.body());
        assertThat(facts(template, "MarketTemplateChanged")).isOne();
    }

    @Test
    void anArchiveAndACreationLeaveNoMarketOfAnArchivedTemplate() {
        for (int round = 0; round < 4; round++) {
            UUID template = markets.active(
                    TEMPLATES, unique(), binding(totalType, sport, List.of("REGULATION"), List.of(), List.of()));
            var body = total((20 + round) + ".5", true);
            body.put("templateId", template);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var made = CompletableFuture.supplyAsync(() -> markets.market(body), pool);
                var archived = CompletableFuture.supplyAsync(
                        () -> definition(TEMPLATES + "/" + template + "/archive", "expectedRevision", 1), pool);
                ok(archived.join());
                var answer = made.join();
                assertThat(answer.status() == 200 || answer.code().equals("UNUSABLE_REFERENCE"))
                        .as(String.valueOf(answer.body()))
                        .isTrue();
            }
            // Whatever the order, the archive committed after or instead of the market.
            assertThat(count(
                            "market_catalog",
                            "SELECT count(*) FROM market m JOIN outbox_event f ON f.aggregate_id = m.id AND"
                                    + " f.event_type = 'MarketDefined' JOIN outbox_event a ON a.aggregate_id ="
                                    + " m.template_id AND a.payload ->> 'archived' = 'true'"
                                    + " WHERE m.template_id = ? AND f.sequence > a.sequence",
                            template))
                    .isZero();
        }
    }

    @Test
    void everySelectionFactIsItsOwnAggregateAndAnArchiveIsStatedOnce() {
        UUID market = id(markets.market(total("40.5", true)));
        int defined = ok(markets.read(market)).body().get("revision").asInt();

        assertThat(count(
                        "market_catalog",
                        "SELECT count(DISTINCT aggregate_id) FROM outbox_event WHERE event_type = 'SelectionDefined'"
                                + " AND aggregate_type = 'MarketSelection' AND schema_version = 2 AND aggregate_id <> ?"
                                + " AND payload ->> 'marketId' = ? AND payload ->> 'id' = aggregate_id::text"
                                + " AND payload ->> 'marketRevision' = aggregate_version::text",
                        market,
                        market.toString()))
                .isEqualTo(2);
        assertThat(facts(market, "MarketArchived")).isZero();

        ok(post(
                stack.markets,
                OPERATIONS,
                MARKETS_API + "/" + market + "/archive",
                stack.command("expectedRevision", defined)));

        assertThat(count(
                        "market_catalog",
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'MarketArchived'"
                                + " AND aggregate_type = 'Market' AND aggregate_version = ?",
                        market,
                        defined + 1))
                .isOne();
    }

    @Test
    void theNaturalKeyMigrationKeepsEarlierFactsAndRefusesTheirFormAndARepeatedKey() throws java.sql.SQLException {
        String schema = "history_" + UUID.randomUUID().toString().replace("-", "");
        var flyway = org.flywaydb.core.Flyway.configure()
                .dataSource(
                        CatalogStack.jdbcUrl("market_catalog"),
                        "market_catalog_owner",
                        "market_catalog-owner-synthetic")
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/market_catalog");
        try (var connection = CatalogStack.connect("market_catalog", "owner");
                var statement = connection.createStatement()) {
            try {
                flyway.target("1").load().migrate();
                statement.execute("SET search_path TO " + schema);
                UUID market = UUID.randomUUID();
                statement.execute(factRow("Market", market, "SelectionDefined", "OVER"));
                statement.execute(factRow("Market", market, "SelectionDefined", "UNDER"));

                flyway.target("latest").load().migrate();

                try (var rows = statement.executeQuery("SELECT count(*) FROM outbox_event")) {
                    rows.next();
                    assertThat(rows.getLong(1)).isEqualTo(2);
                }
                assertThatThrownBy(() -> statement.execute(factRow("Market", market, "SelectionDefined", "DRAW")))
                        .hasMessageContaining("selection_fact_has_own_aggregate");
                statement.execute(factRow("Market", market, "MarketDefined", ""));
                // Another subject no longer makes the same key another fact.
                assertThatThrownBy(() -> statement.execute(factRow("Market", market, "MarketDefined", "x")))
                        .hasMessageContaining("outbox_event_natural_key");
                UUID selection = UUID.randomUUID();
                statement.execute(factRow("MarketSelection", selection, "SelectionDefined", "OVER"));
                assertThatThrownBy(() ->
                                statement.execute(factRow("MarketSelection", selection, "SelectionDefined", "UNDER")))
                        .hasMessageContaining("outbox_event_natural_key");
            } finally {
                statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    private static String factRow(String aggregateType, UUID aggregate, String type, String subject) {
        return "INSERT INTO outbox_event (event_id, event_type, schema_version, aggregate_type, aggregate_id,"
                + " aggregate_version, subject, tenant_id, occurred_at, causation_id, actor, producer,"
                + " idempotency_key, payload, payload_hash) VALUES ('" + UUID.randomUUID() + "', '" + type + "', 1, '"
                + aggregateType + "', '" + aggregate + "', 1, '" + subject + "', '" + UUID.randomUUID()
                + "', now(), 'c', 'a', 'market-catalog', 'k', '{}', repeat('0', 64))";
    }

    @Test
    void aFactThatCannotBeWrittenLeavesNoMarketSelectionOrReceipt() {
        asOwner("market_catalog", "ALTER TABLE outbox_event ADD CONSTRAINT refuse_all CHECK (false) NOT VALID");
        var body = total("30.5", true);
        try {
            assertThat(markets.market(body).status()).isGreaterThanOrEqualTo(400);
            assertThat(count("market_catalog", "SELECT count(*) FROM market WHERE event_id = ?", game.event()))
                    .isZero();
        } finally {
            asOwner("market_catalog", "ALTER TABLE outbox_event DROP CONSTRAINT refuse_all");
        }
        // The receipt was rolled back with the market: the same command now applies.
        id(markets.market(body));
    }

    @Test
    void aRowHeldElsewhereAnswersAsRetryableAndWritesNothing() throws java.sql.SQLException {
        try (var holder = CatalogStack.connect("market_catalog", "owner");
                var statement = holder.createStatement()) {
            holder.setAutoCommit(false);
            statement.execute("SELECT 1 FROM market_definition WHERE id = '" + totals + "' FOR UPDATE");
            var answer = definition(TEMPLATES + "/" + totals + "/archive", "expectedRevision", 1);
            assertThat(answer.status()).as(String.valueOf(answer.body())).isEqualTo(503);
            holder.rollback();
        }
        assertThat(facts(totals, "MarketTemplateChanged")).isOne();
    }

    @Test
    void aReaderCannotWriteAndMalformedInputIsAClientError() {
        assertThat(get(stack.markets, CatalogStack.MARKET_READER, TEMPLATES + "/" + totals + stack.scopeQuery())
                        .status())
                .isEqualTo(200);
        assertThat(post(stack.markets, CatalogStack.MARKET_READER, MARKETS_API, total("31.5", true))
                        .status())
                .isEqualTo(403);
        var nul = total("31.5", true);
        nul.put("reason", "a\u0000b");
        var absent = total("31.5", true);
        absent.put("specifiers", java.util.Arrays.asList((Object) null));
        var huge = total("31.5", true);
        huge.put("specifiers", List.of(specifier("line", "1".repeat(3000))));
        for (var body : List.of(nul, absent, huge)) {
            assertThat(markets.market(body).status()).as(body.toString()).isEqualTo(400);
        }
        assertThat(get(
                                stack.markets,
                                OPERATIONS,
                                TEMPLATES + stack.scopeQuery() + "&sportId=" + sport + "&periodCode=%00")
                        .status())
                .isEqualTo(400);
    }

    @Test
    void anOwnerAnswerThatIsNoAnswerStopsTheCommand() throws java.io.IOException {
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("localhost", 0), 0);
        var slow = new java.util.concurrent.atomic.AtomicBoolean();
        stub.createContext("/", exchange -> {
            if (slow.get()) {
                try {
                    Thread.sleep(3_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] answer = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        stub.start();
        String broken = "http://localhost:" + stub.getAddress().getPort();
        try (var events = stack.startMarkets(CatalogStack.url(stack.catalog), broken);
                var catalog = stack.startMarkets(broken, CatalogStack.url(stack.events))) {
            assertThat(post(events, OPERATIONS, MARKETS_API, total("32.5", true))
                            .code())
                    .isEqualTo("EVENTS_UNAVAILABLE");
            assertThat(post(catalog, OPERATIONS, MARKETS_API, total("32.5", true))
                            .code())
                    .isEqualTo("CATALOG_UNAVAILABLE");
            slow.set(true);
            assertThat(post(catalog, OPERATIONS, MARKETS_API, total("32.5", true))
                            .code())
                    .isEqualTo("CATALOG_UNAVAILABLE");
        } finally {
            stub.stop(0);
        }
        assertThat(count("market_catalog", "SELECT count(*) FROM market WHERE event_id = ?", game.event()))
                .isZero();
    }

    @Test
    void theDatabaseKeepsWhatAMarketMeans() {
        UUID market = id(markets.market(total("14.5", true)));
        for (String change : List.of(
                "UPDATE market SET period_code = 'H1' WHERE id = '%s'",
                "UPDATE market SET state = 'DRAFT', revision = revision + 1 WHERE id = '%s'",
                "DELETE FROM market_selection WHERE market_id = '%s'",
                "INSERT INTO market_selection VALUES ('%s', 'OUTCOME:LATE', 'LATE', null, 9)")) {
            assertThatThrownBy(() -> asOwner("market_catalog", change.formatted(market)))
                    .as(change)
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> asOwner(
                        "market_catalog",
                        "UPDATE market_definition_revision SET name = 'x' WHERE entry_id = '" + totalType + "'"))
                .isInstanceOf(IllegalStateException.class);
    }
}
