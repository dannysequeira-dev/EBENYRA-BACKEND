package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.EVENTS;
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
        assertThat(facts(market, "SelectionDefined")).isEqualTo(3);
        assertThat(facts(windows, "MarketTemplateChanged")).isOne();
        // The same command answers the same and writes nothing again.
        assertThat(ok(markets.market(body)).body()).isEqualTo(made);
        assertThat(facts(market, "SelectionDefined")).isEqualTo(3);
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
                        .status())
                .isNotEqualTo(200);
        assertThat(facts(market, "MarketDefined")).isOne();
        assertThat(facts(market, "SelectionDefined")).isEqualTo(2);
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
