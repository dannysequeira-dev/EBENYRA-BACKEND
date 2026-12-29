package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.PRICING;
import static com.ebenyra.catalog.CatalogStack.count;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.CatalogStack.sha;
import static com.ebenyra.catalog.MarketFixtures.TEMPLATES;
import static com.ebenyra.catalog.MarketFixtures.TYPES;
import static com.ebenyra.catalog.MarketFixtures.binding;
import static com.ebenyra.catalog.MarketFixtures.outcome;
import static com.ebenyra.catalog.MarketFixtures.participant;
import static com.ebenyra.catalog.MarketFixtures.specifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.marketpublication.MarketPublicationApplication;
import com.ebenyra.pricingengine.container.PricingEngineApplication;
import com.ebenyra.probabilitymodel.ProbabilityModelApplication;
import com.ebenyra.sportsfeedadapter.SportsFeedAdapterApplication;
import com.ebenyra.tradingoperations.TradingOperationsApplication;
import com.ebenyra.tradingoperations.application.FollowService;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/** S12 with its real owners S10 and S11, over HTTP and against their own PostgreSQL databases. */
class PricingEngineIT {

    private static final String WITHOUT_ORM = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
            + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration";

    private static CatalogStack stack;
    private static ConfigurableApplicationContext models;
    private static ConfigurableApplicationContext pricing;

    private static UUID event;
    private static UUID home;
    private static UUID total25;
    private static UUID totalTemplate;
    private static UUID resultTemplate;
    private static UUID spreadTemplate;
    private static UUID playerProp;
    private static UUID firstScore;
    private static UUID firstScoreTemplate;
    private static UUID playerPropTemplate;
    private static UUID homeCovers;
    private static UUID awayCovers;
    private static UUID total35;
    private static UUID total15;
    private static UUID threeWay;
    private static UUID propTemplate;
    private static UUID prop;
    private static UUID model;

    private static ConfigurableApplicationContext trading;
    private static ConfigurableApplicationContext publication;
    private static String[] publicationArguments;
    private static final String PROFILES = "/internal/v1/trading/line-profiles";
    private static UUID totalsSport;
    private static UUID awayParticipant;
    private static String[] pricingArguments;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        String scopes = stack.tenant + "/" + stack.book;
        models = ProbabilityModelApplication.builder()
                .run(CatalogStack.arguments(
                        "probability_model",
                        WITHOUT_ORM,
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-models-token"),
                        "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha(PRICING),
                        "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + scopes));
        pricingArguments = CatalogStack.arguments(
                "pricing_engine",
                WITHOUT_ORM,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-token"),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes,
                "--EBENYRA_CALLER_MARKET_PUBLICATION_SHA256=" + sha("synthetic-publication-token"),
                "--EBENYRA_CALLER_MARKET_PUBLICATION_SCOPES=" + scopes,
                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                "--EBENYRA_MARKETS_TOKEN=" + PRICING,
                "--EBENYRA_EVENTS_URL=" + CatalogStack.url(stack.events),
                "--EBENYRA_EVENTS_TOKEN=" + PRICING,
                "--EBENYRA_MODELS_URL=" + CatalogStack.url(models),
                "--EBENYRA_MODELS_TOKEN=" + PRICING);
        pricing = PricingEngineApplication.builder().run(pricingArguments);
        prepare();
        publicationArguments = CatalogStack.arguments(
                "market_publication",
                WITHOUT_ORM,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-invalidation-token"),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_PROBABILITY_MODEL_SHA256=" + sha("synthetic-model-invalidation-token"),
                "--EBENYRA_CALLER_PROBABILITY_MODEL_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SHA256=" + sha("synthetic-feed-invalidation-token"),
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha("synthetic-pricing-invalidation-token"),
                "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha(ExperienceView.BOARD_TOKEN),
                "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + stack.tenant + "/" + stack.book,
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                "--EBENYRA_EVENTS_URL=" + CatalogStack.url(stack.events),
                "--EBENYRA_EVENTS_TOKEN=synthetic-publication-token",
                "--EBENYRA_PRICING_URL=" + CatalogStack.url(pricing),
                "--EBENYRA_PRICING_TOKEN=synthetic-publication-token",
                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                "--EBENYRA_MARKETS_TOKEN=synthetic-publication-token");
        publication = MarketPublicationApplication.builder().run(publicationArguments);
        trading = trading(CatalogStack.url(pricing));
    }

    private static ConfigurableApplicationContext trading(String pricingUrl, String... extra) {
        String scopes = stack.tenant + "/" + stack.book;
        var given = new java.util.ArrayList<>(java.util.Arrays.asList(extra));
        // Given twice, an argument is read as both values joined, so the publication owner is only a default.
        if (given.stream().noneMatch(argument -> argument.startsWith("--EBENYRA_PUBLICATION_URL="))) {
            given.add("--EBENYRA_PUBLICATION_URL=" + CatalogStack.url(publication));
        }
        if (given.stream().noneMatch(argument -> argument.startsWith("--EBENYRA_FEED_URL="))) {
            given.add("--EBENYRA_FEED_URL=http://127.0.0.1:1");
        }
        return TradingOperationsApplication.builder()
                .run(with(
                        CatalogStack.arguments(
                                "trading_operations",
                                WITHOUT_ORM,
                                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                                "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha("synthetic-experience-trading-token"),
                                "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + scopes,
                                "--EBENYRA_PRICING_URL=" + pricingUrl,
                                "--EBENYRA_PRICING_TOKEN=synthetic-trading-token",
                                "--EBENYRA_MODELS_URL=" + CatalogStack.url(models),
                                "--EBENYRA_MODELS_TOKEN=synthetic-trading-models-token",
                                "--EBENYRA_PUBLICATION_TOKEN=synthetic-trading-invalidation-token",
                                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                                "--EBENYRA_MARKETS_TOKEN=synthetic-trading-markets-token",
                                // The tests take up open instructions themselves.
                                "--ebenyra.trading.resume-delay=1h",
                                "--ebenyra.following.poll-delay=1h",
                                "--EBENYRA_FEED_TOKEN=synthetic-trading-feed-token"),
                        given.toArray(String[]::new)));
    }

    @AfterAll
    static void stop() {
        publication.close();
        trading.close();
        pricing.close();
        models.close();
        stack.close();
    }

    private static void prepare() {
        var markets = new MarketFixtures(stack);
        var events = new EventFixtures(stack);
        String code = "P" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        totalsSport = events.sport(code);
        UUID sport = totalsSport;
        var game = markets.game(events, sport, code);
        event = game.event();
        home = game.league().home();
        awayParticipant = game.league().away();

        UUID totalType = markets.active(TYPES, code + "-T", MarketFixtures.total());
        UUID totals = markets.active(
                TEMPLATES, code + "-T", binding(totalType, sport, List.of("REGULATION"), List.of(), List.of()));
        totalTemplate = totals;
        total25 = market(markets, totals, List.of(specifier("line", "2.5")), overUnder());
        total35 = market(markets, totals, List.of(specifier("line", "3.5")), overUnder());
        total15 = market(markets, totals, List.of(specifier("line", "1.5")), overUnder());

        UUID resultType = markets.active(
                TYPES,
                code + "-R",
                Map.of("type", Map.of("specifiers", List.of(), "participants", "SIDES", "outcomes", List.of("DRAW"))));
        UUID results = markets.active(
                TEMPLATES, code + "-R", binding(resultType, sport, List.of("REGULATION"), List.of(), List.of()));
        resultTemplate = results;
        threeWay = market(
                markets,
                results,
                List.of(),
                List.of(participant(home), participant(game.league().away()), outcome("DRAW")));

        // A proposition of the game that no model covers: priced by hand, outcome by outcome.
        UUID propType = markets.active(
                TYPES,
                code + "-P",
                Map.of(
                        "type",
                        Map.of("specifiers", List.of(), "participants", "NONE", "outcomes", List.of("YES", "NO"))));
        propTemplate = markets.active(
                TEMPLATES, code + "-P", binding(propType, sport, List.of("REGULATION"), List.of(), List.of()));
        prop = market(markets, propTemplate, List.of(), List.of(outcome("YES"), outcome("NO")));

        UUID spreadType = markets.active(
                TYPES,
                code + "-S",
                Map.of(
                        "type",
                        Map.of(
                                "specifiers",
                                List.of(
                                        MarketFixtures.rule("line", "DECIMAL", "scale", 2),
                                        MarketFixtures.rule("side", "SIDE")),
                                "participants",
                                "NONE",
                                "outcomes",
                                List.of("COVER", "NOT_COVER"))));
        spreadTemplate = markets.active(
                TEMPLATES, code + "-S", binding(spreadType, sport, List.of("REGULATION"), List.of(), List.of()));
        List<?> covering = List.of(outcome("COVER"), outcome("NOT_COVER"));
        homeCovers = market(
                markets,
                spreadTemplate,
                List.of(specifier("line", "-0.5"), specifier("side", home.toString())),
                covering);
        awayCovers = market(
                markets,
                spreadTemplate,
                List.of(specifier("line", "0.5"), specifier("side", awayParticipant.toString())),
                covering);

        // A proposition about one rostered player of the fixture.
        UUID playerType = markets.active(
                TYPES,
                code + "-Y",
                Map.of(
                        "type",
                        Map.of(
                                "specifiers",
                                List.of(MarketFixtures.rule("player", "PLAYER")),
                                "participants",
                                "NONE",
                                "outcomes",
                                List.of("YES", "NO"))));
        UUID playerTemplate = markets.active(
                TEMPLATES, code + "-Y", binding(playerType, sport, List.of("REGULATION"), List.of(), List.of()));
        playerProp = market(
                markets,
                playerTemplate,
                List.of(specifier("player", game.league().homePlayer().toString())),
                List.of(outcome("YES"), outcome("NO")));
        playerPropTemplate = playerTemplate;
        // A player who is on no roster of this fixture takes no market of it.
        var outsider = new SportFixtures(stack).individual(sport, code + "-OUT");
        assertThat(markets.market(markets.marketBody(
                                event,
                                playerTemplate,
                                "REGULATION",
                                List.of(specifier("player", outsider.toString())),
                                List.of(outcome("YES"), outcome("NO")),
                                true))
                        .code())
                .isEqualTo("INVALID_SPECIFIERS");

        // Which side scores first within an interval, or neither.
        UUID firstType = markets.active(
                TYPES,
                code + "-F",
                Map.of(
                        "type",
                        Map.of(
                                "specifiers",
                                List.of(
                                        MarketFixtures.rule("event", "EVENT_TYPE"),
                                        MarketFixtures.rule("window", "ELAPSED_INTERVAL")),
                                "participants",
                                "SIDES",
                                "outcomes",
                                List.of("NONE"))));
        firstScoreTemplate = markets.active(
                TEMPLATES, code + "-F", binding(firstType, sport, List.of("REGULATION"), List.of("GOAL"), List.of()));
        firstScore = market(
                markets,
                firstScoreTemplate,
                List.of(specifier("event", "GOAL"), specifier("window", "0,1200")),
                List.of(participant(home), participant(awayParticipant), outcome("NONE")));

        model = approvedModel(sport, events.revision(event), game.league().away());
        ok(post(pricing, OPERATIONS, "/internal/v1/pricing-policies", policyCommand()));
    }

    /** A policy is guarded by the version that the caller saw and takes no command key. */
    private static Map<String, Object> policyCommand() {
        Map<String, Object> command = stack.command("expectedVersion", 0, "policy", policy());
        command.remove("idempotencyKey");
        return command;
    }

    private static UUID market(MarketFixtures markets, UUID template, List<?> specifiers, List<?> selections) {
        return UUID.fromString(
                ok(markets.market(markets.marketBody(event, template, "REGULATION", specifiers, selections, true)))
                        .body()
                        .get("id")
                        .asString());
    }

    private static List<?> overUnder() {
        return List.of(outcome("OVER"), outcome("UNDER"));
    }

    private static Map<String, Object> policy() {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("margin", "1/20");
        policy.put("minOverround", "0/1");
        policy.put("maxOverround", "1/10");
        policy.put("minFactor", "101/100");
        policy.put("maxFactor", "101/1");
        policy.put("maxMove", "1/2");
        policy.put("maxReferenceOverround", "3/20");
        policy.put("maxAgeSeconds", 300);
        policy.put("ladderVersion", "synthetic-american/1");
        policy.put("rounding", "DOWN");
        policy.put("maxLine", "100/1");
        policy.put("strategies", List.of("MODEL", "REFERENCE", "MANUAL", "MANUAL_ONE_SIDE", "DERIVED", "CARRIED"));
        policy.put("maxCalibrationShift", "1/5");
        policy.put(
                "markets",
                List.of(
                        mapping(totalTemplate, "TOTAL"),
                        mapping(spreadTemplate, "SPREAD"),
                        mapping(resultTemplate, "THREE_WAY"),
                        mapping(propTemplate, "MANUAL_PARTITION"),
                        mapping(playerPropTemplate, "MANUAL_PARTITION"),
                        mapping(firstScoreTemplate, "MANUAL_PARTITION")));
        return policy;
    }

    private static Map<String, Object> mapping(UUID template, String rule) {
        return Map.of("templateId", template, "templateRevision", 1, "rule", rule, "statisticCode", "GOALS");
    }

    /** The definition revision that a caller reads before it asks for a price. */
    private static int revision(UUID market) {
        return ok(get(stack.markets, OPERATIONS, "/internal/v1/markets/" + market + stack.scopeQuery()))
                .body()
                .get("revision")
                .asInt();
    }

    private static Map<String, Object> calculation(Object... entries) {
        Map<String, Object> command = stack.command(entries);
        command.put("policyVersion", 1);
        return command;
    }

    private static UUID approvedModel(UUID sport, int eventRevision, UUID away) {
        UUID id =
                UUID.fromString(ok(post(models, OPERATIONS, "/internal/v1/models", stack.command("name", "synthetic")))
                        .body()
                        .get("modelId")
                        .asString());
        approveVersion(id, 1, sport, event, eventRevision, home, away);
        return id;
    }

    private static void approveVersion(
            UUID id, int version, UUID sport, UUID event, int eventRevision, UUID home, UUID away) {
        String path = "/internal/v1/models/" + id + "/versions";
        ok(post(
                models,
                OPERATIONS,
                path,
                stack.command(
                        "expectedLatestVersion",
                        version - 1,
                        "coverage",
                        Map.of(
                                "sportId", sport,
                                "eventId", event,
                                "eventRevision", eventRevision,
                                "periodCode", "REGULATION",
                                "statisticCode", "GOALS",
                                "homeParticipantId", home,
                                "awayParticipantId", away,
                                "validUntil", Instant.now().plusSeconds(3_600).toString()),
                        "denominator",
                        "100",
                        "scenarios",
                        List.of(
                                score(0, 0, 10),
                                score(1, 0, 20),
                                score(0, 1, 15),
                                score(1, 1, 20),
                                score(2, 1, 15),
                                score(1, 2, 10),
                                score(3, 1, 10)),
                        "assumptions",
                        "synthetic",
                        "source",
                        "test fixture")));
        ok(post(models, OPERATIONS, path + "/" + version + "/validate", stack.command("expectedRevision", 1)));
        ok(post(models, OPERATIONS, path + "/" + version + "/approve", stack.command("expectedRevision", 2)));
    }

    private static Map<String, Object> score(int home, int away, int weight) {
        return Map.of("home", home, "away", away, "weight", Integer.toString(weight));
    }

    private static Map<String, Object> selection(String key, String american) {
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("key", key);
        selection.put("american", american);
        return selection;
    }

    private static Map<String, Object> typed(UUID market, int expected) {
        return Map.of(
                "marketId",
                market,
                "marketRevision",
                revision(market),
                "strategy",
                "MANUAL",
                "expectedVersion",
                expected,
                "source",
                "trader",
                "selections",
                List.of(selection("OUTCOME:OVER", "-110"), selection("OUTCOME:UNDER", "-110")));
    }

    private static Map<String, Object> modelled(UUID market, int expected) {
        return Map.of(
                "marketId",
                market,
                "marketRevision",
                revision(market),
                "strategy",
                "MODEL",
                "expectedVersion",
                expected,
                "modelId",
                model,
                "modelVersion",
                1,
                "selections",
                List.of(selection("OUTCOME:OVER", null), selection("OUTCOME:UNDER", null)));
    }

    private static Map<String, Object> result(int expected) {
        var sides = new java.util.ArrayList<Map<String, Object>>();
        ok(get(stack.markets, OPERATIONS, "/internal/v1/markets/" + threeWay + stack.scopeQuery()))
                .body()
                .get("selections")
                .forEach(node -> sides.add(selection(node.get("key").asString(), null)));
        return Map.of(
                "marketId", threeWay,
                "marketRevision", revision(threeWay),
                "strategy", "MODEL",
                "expectedVersion", expected,
                "modelId", model,
                "modelVersion", 1,
                "selections", sides);
    }

    @Test
    void aPriceMadeBeforeTheFixtureWentLiveIsNeitherPublishedNorCarried() {
        var events = new EventFixtures(stack);
        var markets = new MarketFixtures(stack);
        String code = "L" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        var game = markets.game(events, totalsSport, code);
        // The same registered template, on a fixture of its own, priced by hand.
        UUID market = UUID.fromString(ok(markets.market(markets.marketBody(
                        game.event(),
                        totalTemplate,
                        "REGULATION",
                        List.of(specifier("line", "2.5")),
                        overUnder(),
                        true)))
                .body()
                .get("id")
                .asString());
        UUID profile = registeredProfile();
        var before = ok(calculate(
                        calculation("profileId", profile, "markets", List.of(mainAt(market, 0, "-110", "-110")))))
                .body();

        events.move(game.event(), "IN_PROGRESS");
        int board = ok(post(
                        publication,
                        OPERATIONS,
                        "/internal/v1/board/events/" + game.event(),
                        stack.command("intent", "ON_BOARD", "expectedRevision", 0)))
                .body()
                .get("revision")
                .asInt();

        // Naming the new board revision does not make an old price current.
        assertThat(publish(before, board).code()).isEqualTo("EVENT_REVISION_CHANGED");
        var carried = new LinkedHashMap<>(typed(market, 1));
        carried.put("strategy", "CARRIED");
        carried.put("selections", List.of(selection("OUTCOME:OVER", null), selection("OUTCOME:UNDER", null)));
        carried.remove("source");
        assertThat(calculate(calculation("profileId", profile, "markets", List.of(carried)))
                        .code())
                .isEqualTo("EVENT_REVISION_CHANGED");

        var live = ok(calculate(
                        calculation("profileId", profile, "markets", List.of(mainAt(market, 1, "-120", "+100")))))
                .body();
        ok(publish(live, board));
    }

    @Test
    void theAlternatesOfALiveFixtureComeBackOnlyWithAModelOfItsNewState() {
        var events = new EventFixtures(stack);
        var markets = new MarketFixtures(stack);
        String code = "V" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        var game = markets.game(events, totalsSport, code);
        UUID market = UUID.fromString(ok(markets.market(markets.marketBody(
                        game.event(),
                        totalTemplate,
                        "REGULATION",
                        List.of(specifier("line", "2.5")),
                        overUnder(),
                        true)))
                .body()
                .get("id")
                .asString());
        UUID profile = registeredProfile();
        UUID own = UUID.fromString(ok(post(models, OPERATIONS, "/internal/v1/models", stack.command("name", "live")))
                .body()
                .get("modelId")
                .asString());
        // The fixture of this test has participants of its own.
        approveVersion(
                own,
                1,
                totalsSport,
                game.event(),
                events.revision(game.event()),
                game.league().home(),
                game.league().away());
        var config = stack.command(
                "profileId",
                profile,
                "marketId",
                market,
                "expectedVersion",
                0,
                "enabled",
                true,
                "above",
                1,
                "below",
                1,
                "increment",
                "0.5",
                "modelId",
                own);
        config.remove("idempotencyKey");
        ok(post(trading, OPERATIONS, "/internal/v1/trading/derivative-families", config));
        String path = "/internal/v1/board/events/" + game.event();
        int board = ok(post(publication, OPERATIONS, path, stack.command("intent", "ON_BOARD", "expectedRevision", 0)))
                .body()
                .get("revision")
                .asInt();
        var before = instruction(profile, "SET_MARKET_PRICES", typed(market, 0));
        before.put("eventId", game.event());
        before.put("expectedBoardRevision", board);
        List<UUID> lines = new java.util.ArrayList<>();
        ok(instruct(trading, before)).body().get("prices").forEach(price -> {
            UUID line = UUID.fromString(price.get("marketId").asString());
            if (!line.equals(market)) {
                lines.add(line);
            }
        });
        assertThat(lines).hasSize(2);

        events.move(game.event(), "IN_PROGRESS");
        // The request is what makes the publication owner see the new state, so it is refused once.
        post(publication, OPERATIONS, path, stack.command("intent", "ON_BOARD", "expectedRevision", board));
        int live = ok(get(publication, OPERATIONS, path + stack.scopeQuery()))
                .body()
                .get("revision")
                .asInt();
        assertThat(offer(market, profile).get("available").asBoolean()).isFalse();
        var recalculation = trading.getBean(com.ebenyra.tradingoperations.application.FamilyRecalculationService.class);

        // No model covers the fixture as it now is: a price stated again stands alone.
        var stated = instruction(profile, "SET_MARKET_PRICES", typed(market, 1));
        stated.put("eventId", game.event());
        stated.put("expectedBoardRevision", live);
        var alone = ok(instruct(trading, stated)).body();
        assertThat(alone.get("state").asString()).isEqualTo("APPLIED");
        assertThat(alone.get("prices").size()).isEqualTo(1);
        recalculation.recalculate();
        assertThat(current(market, profile).get("version").asLong()).isEqualTo(2);

        approveVersion(
                own,
                2,
                totalsSport,
                game.event(),
                events.revision(game.event()),
                game.league().home(),
                game.league().away());
        recalculation.recalculate();
        var offered = current(market, profile);
        assertThat(offered.get("version").asLong()).isEqualTo(3);
        assertThat(offered.get("strategy").asString()).isEqualTo("CARRIED");
        assertThat(offer(market, profile).get("available").asBoolean()).isTrue();
        assertThat(lines)
                .allSatisfy(
                        line -> assertThat(offer(line, profile).get("available").asBoolean())
                                .isTrue());

        events.move(game.event(), "ABANDONED");
        post(publication, OPERATIONS, path, stack.command("intent", "ON_BOARD", "expectedRevision", 0));
        assertThat(offer(market, profile).get("available").asBoolean()).isFalse();
        recalculation.recalculate();
        assertThat(lines)
                .allSatisfy(
                        line -> assertThat(offer(line, profile).get("available").asBoolean())
                                .isFalse());
        assertThat(current(market, profile).get("version").asLong()).isEqualTo(3);
    }

    @Test
    void aGamePropositionIsPricedByHandAndPublished() {
        int board = board("ON_BOARD", view());
        Map<String, Object> typed = new LinkedHashMap<>(typed(prop, 0));
        typed.put("selections", List.of(selection("OUTCOME:YES", "+150"), selection("OUTCOME:NO", "-190")));
        UUID profile = registeredProfile();

        var applied = ok(instruct(trading, published(instruction(profile, "SET_MARKET_PRICES", typed), board)))
                .body();

        assertThat(applied.get("state").asString()).isEqualTo("APPLIED");
        assertThat(offer(prop, profile).get("available").asBoolean()).isTrue();
        // A proposition has no line and belongs to no family.
        assertThat(current(prop, profile).get("strategy").asString()).isEqualTo("MANUAL");
        board("OFF_BOARD", null);
    }

    @Test
    void theFirstSideToScoreInAnIntervalIsPricedAsAWholeAndNoModelCoversIt() {
        int board = board("ON_BOARD", view());
        String homeKey = "PARTICIPANT:" + home;
        String awayKey = "PARTICIPANT:" + awayParticipant;
        UUID profile = registeredProfile();
        Map<String, Object> short2 = new LinkedHashMap<>(typed(firstScore, 0));
        short2.put("selections", List.of(selection(homeKey, "-110"), selection(awayKey, "-110")));
        assertThat(calculate(calculation("profileId", profile, "markets", List.of(short2)))
                        .code())
                .as("a batch without NONE, inside the margin band")
                .isEqualTo("INCOMPLETE_BATCH");

        Map<String, Object> whole = new LinkedHashMap<>(typed(firstScore, 0));
        whole.put(
                "selections",
                List.of(selection(homeKey, "+100"), selection(awayKey, "+180"), selection("OUTCOME:NONE", "+500")));
        var applied = ok(instruct(trading, published(instruction(profile, "SET_MARKET_PRICES", whole), board)))
                .body();

        assertThat(applied.get("state").asString()).as(applied.toString()).isEqualTo("APPLIED");
        assertThat(offer(firstScore, profile).get("available").asBoolean()).isTrue();
        Map<String, Object> modelled = new LinkedHashMap<>(modelled(firstScore, 1));
        modelled.put(
                "selections", List.of(Map.of("key", homeKey), Map.of("key", awayKey), Map.of("key", "OUTCOME:NONE")));
        var refused = calculate(calculation("profileId", profile, "markets", List.of(modelled)));
        assertThat(refused.code()).isEqualTo("COVERAGE_MISMATCH");
        board("OFF_BOARD", null);
    }

    @Test
    void aPlayerPropositionIsPricedByHandAndPublishedAndNoModelCoversIt() {
        int board = board("ON_BOARD", view());
        Map<String, Object> typed = new LinkedHashMap<>(typed(playerProp, 0));
        typed.put("selections", List.of(selection("OUTCOME:YES", "+210"), selection("OUTCOME:NO", "-280")));
        UUID profile = registeredProfile();

        var applied = ok(instruct(trading, published(instruction(profile, "SET_MARKET_PRICES", typed), board)))
                .body();

        assertThat(applied.get("state").asString()).isEqualTo("APPLIED");
        assertThat(offer(playerProp, profile).get("available").asBoolean()).isTrue();
        assertThat(current(playerProp, profile).get("strategy").asString()).isEqualTo("MANUAL");
        // The model states a distribution of the score and nothing about a player.
        Map<String, Object> modelled = new LinkedHashMap<>(modelled(playerProp, 1));
        modelled.put("selections", List.of(Map.of("key", "OUTCOME:YES"), Map.of("key", "OUTCOME:NO")));
        var refused = calculate(calculation("profileId", profile, "markets", List.of(modelled)));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.code()).isEqualTo("COVERAGE_MISMATCH");
        assertThat(current(playerProp, profile).get("version").asLong()).isEqualTo(1);
        board("OFF_BOARD", null);
    }

    @Test
    void aFactThatCannotBeWrittenUndoesThePriceThePublicationTheInstructionAndTheModelStep() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "44.5")), overUnder());
        UUID profile = registeredProfile();
        int board = board("ON_BOARD", view());

        var priced = calculation("profileId", profile, "markets", List.of(mainAt(market, 0, "-110", "-110")));
        var batch = undoneThenDone("pricing_engine", () -> calculate(priced));
        assertThat(batch).isNotNull();

        undoneThenDone("market_publication", () -> publish(batch, board));
        assertThat(offer(market, profile).get("available").asBoolean()).isTrue();

        UUID other = registeredProfile();
        var instructed = published(instruction(other, "SET_MARKET_PRICES", typed(market, 0)), board);
        withoutFacts(
                "trading_operations",
                () -> assertThat(instruct(trading, instructed).status()).isGreaterThanOrEqualTo(500));
        assertThat(ok(instruct(trading, instructed)).body().get("state").asString())
                .isEqualTo("APPLIED");

        UUID unused = approvedModel(totalsSport, new EventFixtures(stack).revision(event), awayParticipant);
        var retire = stack.command("expectedRevision", 3);
        undoneThenDone(
                "probability_model",
                () -> post(models, OPERATIONS, "/internal/v1/models/" + unused + "/versions/1/retire", retire));
        board("OFF_BOARD", null);
    }

    private static void withoutFacts(String service, Runnable work) {
        CatalogStack.asOwner(service, "REVOKE INSERT ON outbox_event FROM " + service + "_app");
        try {
            work.run();
        } finally {
            CatalogStack.asOwner(service, "GRANT INSERT ON outbox_event TO " + service + "_app");
        }
    }

    /** The same request fails while its fact cannot be written, and then succeeds as if it had never been tried. */
    private static JsonNode undoneThenDone(String service, java.util.function.Supplier<CatalogStack.Response> request) {
        withoutFacts(service, () -> assertThat(request.get().status()).isGreaterThanOrEqualTo(500));
        return ok(request.get()).body();
    }

    private static Map<String, Object> derived(UUID market, int expected, UUID main) {
        var line = new LinkedHashMap<>(modelled(market, expected));
        line.put("strategy", "DERIVED");
        line.put("mainMarketId", main);
        return line;
    }

    private static Map<String, Object> mainAt(UUID market, int expected, String over, String under) {
        var main = new LinkedHashMap<>(typed(market, expected));
        main.put("selections", List.of(selection("OUTCOME:OVER", over), selection("OUTCOME:UNDER", under)));
        return main;
    }

    private static java.math.BigDecimal overReturn(JsonNode batch) {
        String[] parts = selected(batch, "OUTCOME:OVER").get("net").asString().split("/");
        return new java.math.BigDecimal(parts[0])
                .divide(new java.math.BigDecimal(parts.length == 1 ? "1" : parts[1]), java.math.MathContext.DECIMAL64);
    }

    @Test
    void linesAroundAMainLineArePricedFromItAndMoveWithIt() {
        UUID profile = registeredProfile();
        // No scenario has that many goals, so no price exists for this line.
        UUID total55 =
                market(new MarketFixtures(stack), totalTemplate, List.of(specifier("line", "42.5")), overUnder());
        var command = calculation(
                "profileId",
                profile,
                "markets",
                List.of(
                        mainAt(total25, 0, "-110", "-110"),
                        derived(total15, 0, total25),
                        derived(total35, 0, total25),
                        derived(total55, 0, total25)));

        var generation = ok(calculate(command)).body();

        var batches = generation.get("batches");
        assertThat(batches).hasSize(3);
        assertThat(generation.get("refused")).hasSize(1);
        assertThat(generation.get("refused").get(0).get("marketId").asString()).isEqualTo(total55.toString());
        assertThat(overReturn(of(batches, total15))).isLessThan(overReturn(of(batches, total25)));
        assertThat(overReturn(of(batches, total35))).isGreaterThan(overReturn(of(batches, total25)));
        var calibration = of(batches, total35).get("calibration");
        assertThat(calibration.get("mainMarketId").asString()).isEqualTo(total25.toString());
        assertThat(calibration.get("mainVersion").asLong()).isEqualTo(1);
        assertThat(calibration.get("targetShare").asString()).isEqualTo("1/2");
        assertThat(ok(calculate(command)).body()).isEqualTo(generation);
        assertThat(ok(price(total35, profile, "")).body()).isEqualTo(of(batches, total35));

        // Only the odds of the main line change: the other lines are calculated again from them.
        var moved = ok(calculate(calculation(
                        "profileId",
                        profile,
                        "markets",
                        List.of(
                                mainAt(total25, 1, "-130", "+100"),
                                derived(total15, 1, total25),
                                derived(total35, 1, total25)))))
                .body()
                .get("batches");
        assertThat(overReturn(of(moved, total15))).isLessThan(overReturn(of(batches, total15)));
        assertThat(overReturn(of(moved, total35))).isLessThan(overReturn(of(batches, total35)));

        // Carried with its main line, a price keeps what it was made from and its expiry.
        var carriedMain = new LinkedHashMap<>(derived(total25, 2, total25));
        var carried = new LinkedHashMap<>(derived(total35, 2, total25));
        for (var entry : List.of(carriedMain, carried)) {
            entry.put("strategy", "CARRIED");
            entry.remove("mainMarketId");
            entry.remove("modelId");
            entry.remove("modelVersion");
        }
        var alone = ok(calculate(calculation("profileId", profile, "markets", List.of(carriedMain, carried))))
                .body()
                .get("batches");
        var again = of(alone, total35);
        assertThat(again.get("version").asLong()).isEqualTo(3);
        assertThat(again.get("selections")).isEqualTo(of(moved, total35).get("selections"));
        assertThat(again.get("validUntil")).isEqualTo(of(moved, total35).get("validUntil"));
        assertThat(again.get("calibration").get("mainVersion").asLong()).isEqualTo(3);

        // A line cannot be derived without its main line in the same calculation.
        assertThat(calculate(calculation("profileId", profile, "markets", List.of(derived(total15, 2, total25))))
                        .code())
                .isEqualTo("INVALID_REQUEST");
    }

    @Test
    void commandsThatRaceForTheSameMarketsInOppositeOrderLeaveOneWholeGeneration() throws Exception {
        UUID profile = UUID.randomUUID();
        List<java.util.concurrent.Callable<CatalogStack.Response>> racing = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            var markets = i % 2 == 0
                    ? List.of(typed(total25, 0), typed(total35, 0))
                    : List.of(typed(total35, 0), typed(total25, 0));
            var command = calculation("profileId", profile, "markets", markets);
            racing.add(() -> calculate(command));
        }
        List<CatalogStack.Response> answers = new java.util.ArrayList<>();
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (var answer : threads.invokeAll(racing)) {
                answers.add(answer.get());
            }
        }
        // One wins; every other is told of the version it did not see, and none meets a deadlock or a fault.
        assertThat(answers).extracting(CatalogStack.Response::status).containsOnly(200, 409);
        assertThat(answers).filteredOn(answer -> answer.status() == 200).hasSize(1);
        var first = ok(price(total25, profile, "")).body();
        var second = ok(price(total35, profile, "")).body();
        assertThat(first.get("version").asLong()).isEqualTo(1);
        assertThat(second.get("version").asLong()).isEqualTo(1);
        assertThat(second.get("generationId")).isEqualTo(first.get("generationId"));
    }

    @Test
    void theTwoSidesOfOneSpreadArePricedAsEachOthersCounterpart() {
        UUID profile = UUID.randomUUID();
        var batch = ok(calculate(calculation(
                        "profileId", profile, "markets", List.of(covered(homeCovers), covered(awayCovers)))))
                .body();

        assertThat(batch.get("batches")).hasSize(2);
        var homeSide = ok(price(homeCovers, profile, "")).body();
        var awaySide = ok(price(awayCovers, profile, "")).body();
        assertThat(awaySide.get("generationId")).isEqualTo(homeSide.get("generationId"));
        // Home at -0.5 covering is away at +0.5 not covering: one result, one price.
        assertThat(shown(homeSide, "OUTCOME:COVER")).isEqualTo(shown(awaySide, "OUTCOME:NOT_COVER"));
        assertThat(shown(homeSide, "OUTCOME:NOT_COVER")).isEqualTo(shown(awaySide, "OUTCOME:COVER"));
        assertThat(shown(homeSide, "OUTCOME:COVER")).isNotEqualTo(shown(homeSide, "OUTCOME:NOT_COVER"));
    }

    private static Map<String, Object> covered(UUID market) {
        Map<String, Object> entry = new LinkedHashMap<>(modelled(market, 0));
        entry.put("selections", List.of(Map.of("key", "OUTCOME:COVER"), Map.of("key", "OUTCOME:NOT_COVER")));
        return entry;
    }

    private static String shown(JsonNode price, String key) {
        for (JsonNode selection : price.get("selections")) {
            if (selection.get("key").asString().equals(key)) {
                return selection.get("american").asString();
            }
        }
        throw new AssertionError("No selection " + key + " in " + price);
    }

    private static CatalogStack.Response calculate(Map<String, Object> body) {
        return post(pricing, OPERATIONS, "/internal/v1/price-calculations", body);
    }

    private static CatalogStack.Response price(UUID market, UUID profile, String more) {
        return get(
                pricing,
                OPERATIONS,
                "/internal/v1/prices/" + market + more + stack.scopeQuery() + "&profileId=" + profile);
    }

    private static JsonNode of(JsonNode batches, UUID market) {
        for (JsonNode batch : batches) {
            if (batch.get("marketId").asString().equals(market.toString())) {
                return batch;
            }
        }
        throw new AssertionError(market + " was not priced");
    }

    private static JsonNode selected(JsonNode batch, String key) {
        for (JsonNode selection : batch.get("selections")) {
            if (selection.get("key").asString().equals(key)) {
                return selection;
            }
        }
        throw new AssertionError(key + " is not in " + batch);
    }

    @Test
    void oneModelPricesAFamilyUnderOneGenerationAndARepeatAnswersTheSame() {
        UUID profile = registeredProfile();
        var command = calculation(
                "profileId", profile, "markets", List.of(modelled(total25, 0), modelled(total35, 0), result(0)));

        var generation = ok(calculate(command)).body();

        var batches = generation.get("batches");
        assertThat(batches).hasSize(3);
        // 35 of 100 scenarios have three or more goals, 10 of 100 four or more.
        assertThat(selected(of(batches, total25), "OUTCOME:OVER")
                        .get("fairShare")
                        .asString())
                .isEqualTo("7/20");
        assertThat(selected(of(batches, total35), "OUTCOME:OVER")
                        .get("fairShare")
                        .asString())
                .isEqualTo("1/10");
        assertThat(selected(of(batches, threeWay), "OUTCOME:DRAW")
                        .get("fairShare")
                        .asString())
                .isEqualTo("3/10");
        assertThat(of(batches, total25).get("artifactHash").asString()).hasSize(64);
        assertThat(ok(calculate(command)).body()).isEqualTo(generation);
        assertThat(ok(price(total25, profile, "")).body()).isEqualTo(of(batches, total25));
        assertThat(price(total25, UUID.randomUUID(), "").status()).isEqualTo(404);
        var altered = new LinkedHashMap<>(command);
        altered.put("reason", "another");
        assertThat(calculate(altered).code()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(facts("PriceVersionPublished", generation.get("generationId").asString()))
                .isEqualTo(3);
    }

    @Test
    void aRefusedFamilyWritesNoPriceAndKeepsOneRefusalOfTheCommand() {
        UUID profile = registeredProfile();
        var command = calculation("profileId", profile, "markets", List.of(modelled(total25, 0), modelled(total35, 4)));

        assertThat(calculate(command).code()).isEqualTo("VERSION_CONFLICT");
        assertThat(calculate(command).code()).isEqualTo("VERSION_CONFLICT");

        assertThat(price(total25, profile, "").status()).isEqualTo(404);
        assertThat(CatalogStack.count(
                        "pricing_engine",
                        "SELECT count(*) FROM price_refusal WHERE command_key = ?",
                        command.get("idempotencyKey")))
                .isEqualTo(1);
    }

    @Test
    void aOneSideChangeAppendsAVersionAndKeepsTheHistory() {
        UUID profile = registeredProfile();
        ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total25, 0)))));
        var change = Map.of(
                "marketId",
                total25,
                "marketRevision",
                revision(total25),
                "strategy",
                "MANUAL_ONE_SIDE",
                "expectedVersion",
                1,
                "source",
                "trader",
                "selections",
                List.of(selection("OUTCOME:OVER", "+150"), selection("OUTCOME:UNDER", null)));

        var changed = ok(calculate(calculation("profileId", profile, "markets", List.of(change))))
                .body()
                .get("batches")
                .get(0);

        assertThat(changed.get("version").asInt()).isEqualTo(2);
        assertThat(selected(changed, "OUTCOME:OVER").get("american").asString()).isEqualTo("+150");
        // 1.05 - 0.4 leaves 0.65 for the other side, -185.7, which the ladder rounds down to -186.
        assertThat(selected(changed, "OUTCOME:UNDER").get("american").asString())
                .isEqualTo("-186");
        assertThat(selected(changed, "OUTCOME:UNDER").get("fairShare").isNull()).isTrue();
        var history = ok(price(total25, profile, "/history")).body();
        assertThat(history).hasSize(2);
        assertThat(ok(price(total25, profile, "/versions/1")).body()).isEqualTo(history.get(0));
        assertThatThrownBy(() -> CatalogStack.asOwner(
                        "pricing_engine", "UPDATE price_batch SET content = '{}' WHERE market_id = '" + total25 + "'"))
                .hasRootCauseInstanceOf(SQLException.class);
        assertThatThrownBy(() -> CatalogStack.asOwner("pricing_engine", "UPDATE price_pointer SET version = 1"))
                .hasRootCauseInstanceOf(SQLException.class);
    }

    @Test
    void anUnknownCallerAnotherScopeAndAnUnknownMarketGetNothing() {
        var command = calculation("profileId", UUID.randomUUID(), "markets", List.of(modelled(total25, 0)));
        assertThat(post(pricing, "unknown", "/internal/v1/price-calculations", command)
                        .status())
                .isEqualTo(401);
        assertThat(post(pricing, PRICING, "/internal/v1/price-calculations", command)
                        .status())
                .isEqualTo(401);
        var foreign = new LinkedHashMap<>(command);
        foreign.put("bookId", UUID.randomUUID());
        assertThat(calculate(foreign).status()).isEqualTo(403);
        var unknown = new LinkedHashMap<>(modelled(total25, 0));
        unknown.put("marketId", UUID.randomUUID());
        assertThat(calculate(calculation("profileId", UUID.randomUUID(), "markets", List.of(unknown)))
                        .status())
                .isEqualTo(404);
    }

    @Test
    void aRefusalNamesTheMarketThatCausedItWhereverItStands() {
        var stale = new LinkedHashMap<>(modelled(total25, 0));
        stale.put("expectedVersion", 3);
        var command = calculation("profileId", UUID.randomUUID(), "markets", List.of(stale, modelled(total35, 0)));

        assertThat(calculate(command).code()).isEqualTo("VERSION_CONFLICT");

        assertThat(CatalogStack.count(
                        "pricing_engine",
                        "SELECT count(*) FROM price_refusal WHERE command_key = ? AND market_id = ?",
                        command.get("idempotencyKey"),
                        total25))
                .isEqualTo(1);
    }

    @Test
    void aStaleRevisionPolicyOrSecondModelIsRefused() {
        var stale = new LinkedHashMap<>(modelled(total25, 0));
        stale.put("marketRevision", revision(total25) + 1);
        assertThat(calculate(calculation("profileId", UUID.randomUUID(), "markets", List.of(stale)))
                        .code())
                .isEqualTo("MARKET_CHANGED");
        var old = calculation("profileId", UUID.randomUUID(), "markets", List.of(modelled(total25, 0)));
        old.put("policyVersion", 2);
        assertThat(calculate(old).code()).isEqualTo("POLICY_CHANGED");
        var other = new LinkedHashMap<>(modelled(total35, 0));
        other.put("modelVersion", 2);
        assertThat(calculate(calculation(
                                "profileId", UUID.randomUUID(), "markets", List.of(modelled(total25, 0), other)))
                        .code())
                .isEqualTo("MIXED_MODELS");
    }

    private static long facts(String type, String generation) {
        return CatalogStack.count(
                "pricing_engine",
                "SELECT count(*) FROM outbox_event WHERE event_type = ? AND payload ->> 'generationId' = ?",
                type,
                generation);
    }

    @Test
    void theTickerFeedGivesEveryStateOfAnInstructionWithItsCalculatedOddsInOrder() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "48.5")), overUnder());
        UUID profile = registeredProfile();
        String since = java.time.Instant.now().minusSeconds(5).toString();
        ok(instruct(trading, instruction(profile, "SET_MARKET_PRICES", typed(market, 0))));

        String path = "/internal/v1/trading/ticker-feed" + stack.scopeQuery() + "&since=" + since;
        var mine = ok(get(trading, OPERATIONS, path))
                .body()
                .get("data")
                .valueStream()
                .filter(entry ->
                        entry.get("instruction").get("profileId").asString().equals(profile.toString()))
                .toList();
        assertThat(mine).extracting(entry -> entry.get("state").asString()).containsExactly("RECEIVED", "CALCULATED");
        var priced = mine.get(1).get("instruction").get("prices").get(0);
        assertThat(priced.get("line").asString()).isEqualTo("48.5");
        assertThat(priced.get("selections").size()).isEqualTo(2);
        assertThat(priced.get("selections").get(0).get("american").asString()).isNotBlank();

        // The board query service reads the same with its own credential.
        var read = new com.ebenyra.experiencequery.adapter.out.http.HttpTradingFeed(
                        java.net.URI.create(CatalogStack.url(trading)),
                        "synthetic-experience-trading-token",
                        org.springframework.web.client.RestClient.builder(),
                        CatalogStack.JSON,
                        trading.getBean(com.ebenyra.infrastructure.platform.TransportPolicy.class))
                        .transitions(
                                new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book),
                                java.time.Instant.parse(since),
                                0)
                        .stream()
                        .filter(transition -> transition.profileId().equals(profile))
                        .toList();
        assertThat(read).hasSize(2);
        assertThat(read.get(1).markets().get(0).line()).isEqualTo("48.5");
        assertThat(read.get(1).markets().get(0).odds()).hasSize(2);
        assertThat(read.get(1).generationId()).isNotNull();

        long first = mine.get(0).get("sequence").asLong();
        assertThat(ok(get(trading, OPERATIONS, path + "&after=" + first + "&limit=1"))
                        .body()
                        .get("data")
                        .size())
                .isOne();
        assertThat(get(trading, OPERATIONS, path + "&limit=201").status()).isEqualTo(400);
    }

    private static UUID registeredProfile() {
        UUID profile = UUID.randomUUID();
        ok(post(trading, OPERATIONS, PROFILES, lineProfile(profile, "ALTERNATE", true, 0)));
        return profile;
    }

    private static Map<String, Object> lineProfile(UUID profile, String kind, boolean active, int expected) {
        Map<String, Object> body = stack.command(
                "profileId", profile, "kind", kind, "name", "synthetic", "active", active, "expectedVersion", expected);
        // Configuration is guarded by its expected version, not by a key.
        body.remove("idempotencyKey");
        return body;
    }

    @Test
    void onlyARegisteredProfileThatIsNotRetiredPrices() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "46.5")), overUnder());
        UUID unregistered = UUID.randomUUID();
        assertThat(instruct(trading, instruction(unregistered, "SET_MARKET_PRICES", typed(market, 0)))
                        .code())
                .isEqualTo("PROFILE_UNKNOWN");

        UUID main = UUID.randomUUID();
        ok(post(trading, OPERATIONS, PROFILES, lineProfile(main, "MAIN", true, 0)));
        assertThat(post(trading, OPERATIONS, PROFILES, lineProfile(UUID.randomUUID(), "MAIN", true, 0))
                        .code())
                .isEqualTo("MAIN_PROFILE_EXISTS");
        assertThat(post(trading, OPERATIONS, PROFILES, lineProfile(main, "ALTERNATE", true, 1))
                        .code())
                .isEqualTo("PROFILE_KIND");
        assertThat(post(trading, OPERATIONS, PROFILES, lineProfile(main, "MAIN", false, 1))
                        .code())
                .isEqualTo("INVALID_PROFILE");

        UUID profile = registeredProfile();
        var set = instruction(profile, "SET_MARKET_PRICES", typed(market, 0));
        ok(instruct(trading, set));
        assertThat(post(trading, OPERATIONS, PROFILES, lineProfile(profile, "ALTERNATE", false, 0))
                        .code())
                .isEqualTo("STALE_VERSION");
        ok(post(trading, OPERATIONS, PROFILES, lineProfile(profile, "ALTERNATE", false, 1)));
        assertThat(instruct(trading, instruction(profile, "SET_MARKET_PRICES", typed(market, 1)))
                        .code())
                .isEqualTo("PROFILE_RETIRED");
        // What was already recorded is still answered to its key.
        assertThat(ok(instruct(trading, set)).body().get("state").asString()).isEqualTo("CALCULATED");
        assertThat(count(
                        "trading_operations",
                        "SELECT count(*) FROM trading_line_profile WHERE profile_id = ?",
                        profile))
                .isEqualTo(2);
    }

    private static Map<String, Object> instruction(UUID profile, String type, Object... markets) {
        Map<String, Object> command = stack.command("profileId", profile, "type", type, "policyVersion", 1);
        command.put("markets", List.of(markets));
        return command;
    }

    private static CatalogStack.Response instruct(ConfigurableApplicationContext at, Map<String, Object> command) {
        return post(at, OPERATIONS, "/internal/v1/trading/instructions", command);
    }

    private static Map<String, Object> traded(String strategy, int expected, String over, String under) {
        return Map.of(
                "marketId",
                total25,
                "marketRevision",
                revision(total25),
                "strategy",
                strategy,
                "expectedVersion",
                expected,
                "source",
                "trader",
                "selections",
                List.of(selection("OUTCOME:OVER", over), selection("OUTCOME:UNDER", under)));
    }

    @Test
    void aTraderInstructionIsPublishedOnceAndLeavesNoPublishedMarketBehind() {
        var fixtures = new MarketFixtures(stack);
        UUID first = market(fixtures, totalTemplate, List.of(specifier("line", "12.5")), overUnder());
        UUID second = market(fixtures, totalTemplate, List.of(specifier("line", "13.5")), overUnder());
        UUID profile = registeredProfile();
        int board = board("ON_BOARD", view());

        var command = published(instruction(profile, "SET_MARKET_PRICES", typed(first, 0), typed(second, 0)), board);
        var applied = ok(instruct(trading, command)).body();
        assertThat(applied.get("state").asString()).isEqualTo("APPLIED");
        assertThat(offer(first, profile).get("available").asBoolean()).isTrue();
        assertThat(offer(second, profile).get("available").asBoolean()).isTrue();
        assertThat(ok(instruct(trading, command)).body()).isEqualTo(applied);

        // Leaving a published market out would take it down, so it has to be said.
        var narrower = published(instruction(profile, "SET_MARKET_PRICES", typed(first, 1)), board);
        assertThat(instruct(trading, narrower).code()).isEqualTo("INCOMPLETE_FAMILY");
        narrower.put("withdrawnMarketIds", List.of(second));
        narrower.put("expectedBoardRevision", board + 7);
        var failed = ok(instruct(trading, narrower)).body();
        assertThat(failed.get("state").asString()).isEqualTo("FAILED");
        assertThat(failed.get("refusalCode").asString()).isEqualTo("REVISION_CONFLICT");
        assertThat(offer(second, profile).get("available").asBoolean()).isTrue();

        // The failure freed the event, and the price it wrote is superseded by the next one.
        var again = published(instruction(profile, "SET_MARKET_PRICES", typed(first, 2)), board);
        again.put("withdrawnMarketIds", List.of(second));
        assertThat(ok(instruct(trading, again)).body().get("state").asString()).isEqualTo("APPLIED");
        assertThat(offer(second, profile).get("available").asBoolean()).isFalse();
        board("OFF_BOARD", null);
    }

    @Test
    void anInstructionWhosePublicationGotNoAnswerIsFinishedByTheWorker() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "14.5")), overUnder());
        UUID profile = registeredProfile();
        var command = published(instruction(profile, "SET_MARKET_PRICES", typed(market, 0)), board("ON_BOARD", view()));
        try (var cut = trading(CatalogStack.url(pricing), "--EBENYRA_PUBLICATION_URL=http://127.0.0.1:1")) {
            var open = ok(instruct(cut, command)).body();
            assertThat(open.get("state").asString()).isEqualTo("PUBLICATION_PENDING");
            assertThat(instruct(cut, published(instruction(profile, "SET_MARKET_PRICES", typed(market, 1)), 1))
                            .code())
                    .isEqualTo("INSTRUCTION_IN_PROGRESS");
        }
        var instructions = trading.getBean(com.ebenyra.tradingoperations.application.InstructionService.class);
        instructions.resume();
        assertThat(instructions.unsettled().open()).isZero();
        assertThat(ok(instruct(trading, command)).body().get("state").asString())
                .isEqualTo("APPLIED");
        assertThat(offer(market, profile).get("available").asBoolean()).isTrue();
        board("OFF_BOARD", null);
    }

    @Test
    void theMainLineMovesOnlyWhenItsTargetIsPublishedAndOnlyWithinItsFamily() {
        var fixtures = new MarketFixtures(stack);
        UUID first = market(fixtures, totalTemplate, List.of(specifier("line", "15.5")), overUnder());
        UUID second = market(fixtures, totalTemplate, List.of(specifier("line", "16.5")), overUnder());
        UUID profile = registeredProfile();
        int board = board("ON_BOARD", view());

        var set = move(profile, board, null, first, 0, typed(first, 0), typed(second, 0));
        assertThat(ok(instruct(trading, set)).body().get("state").asString()).isEqualTo("APPLIED");
        assertThat(mainLine(profile).get("marketId").asString()).isEqualTo(first.toString());

        var stale = move(profile, board, null, second, 0, typed(first, 1), typed(second, 1));
        assertThat(instruct(trading, stale).code()).isEqualTo("STALE_MAIN_LINE");
        var foreign = move(profile, board, threeWay, second, 1, typed(first, 1), typed(second, 1));
        assertThat(instruct(trading, foreign).code()).isEqualTo("OTHER_FAMILY");

        var refused = move(profile, board + 9, first, second, 1, typed(first, 1), typed(second, 1));
        assertThat(ok(instruct(trading, refused)).body().get("state").asString())
                .isEqualTo("FAILED");
        assertThat(mainLine(profile).get("marketId").asString()).isEqualTo(first.toString());

        var moved = move(profile, board, first, second, 1, typed(first, 2), typed(second, 2));
        var applied = ok(instruct(trading, moved)).body();
        assertThat(applied.get("state").asString()).isEqualTo("APPLIED");
        assertThat(ok(instruct(trading, moved)).body()).isEqualTo(applied);
        assertThat(mainLine(profile).get("marketId").asString()).isEqualTo(second.toString());
        assertThat(mainLine(profile).get("revision").asInt()).isEqualTo(2);

        // An archived line can still be moved away from, or its family's pointer could never change again.
        ok(fixtures.change(second, "archive", revision(second)));
        var away = move(profile, board, second, first, 2, typed(first, 3));
        away.put("withdrawnMarketIds", List.of(second));
        assertThat(ok(instruct(trading, away)).body().get("state").asString()).isEqualTo("APPLIED");
        board("OFF_BOARD", null);
    }

    private static Map<String, Object> move(
            UUID profile, int board, UUID from, UUID to, int expected, Object... markets) {
        var command = published(instruction(profile, "MOVE_MAIN_LINE", markets), board);
        Map<String, Object> line = new java.util.HashMap<>();
        line.put("fromMarketId", from);
        line.put("toMarketId", to);
        line.put("expectedRevision", expected);
        command.put("mainLine", line);
        return command;
    }

    private static tools.jackson.databind.JsonNode mainLine(UUID profile) {
        return ok(get(
                        trading,
                        OPERATIONS,
                        "/internal/v1/trading/main-lines" + stack.scopeQuery() + "&profileId=" + profile + "&eventId="
                                + event))
                .body()
                .get("data")
                .get(0);
    }

    private static Map<String, Object> published(Map<String, Object> command, int board) {
        command.put("eventId", event);
        command.put("expectedBoardRevision", board);
        return command;
    }

    @Test
    void aTraderInstructionIsCalculatedOnceAndAStaleOneIsRejected() {
        UUID profile = registeredProfile();
        var set = instruction(profile, "SET_MARKET_PRICES", traded("MANUAL", 0, "-110", "-110"));

        var first = ok(instruct(trading, set)).body();
        assertThat(first.get("state").asString()).isEqualTo("CALCULATED");
        assertThat(first.get("actor").asString()).isEqualTo("operations");
        assertThat(first.get("prices").get(0).get("version").asInt()).isEqualTo(1);
        assertThat(ok(instruct(trading, set)).body()).isEqualTo(first);
        var altered = new LinkedHashMap<>(set);
        altered.put("reason", "another reason");
        assertThat(instruct(trading, altered).code()).isEqualTo("IDEMPOTENCY_CONFLICT");

        var adjusted = ok(instruct(
                        trading,
                        instruction(profile, "ADJUST_SELECTION_ODDS", traded("MANUAL_ONE_SIDE", 1, "+100", null))))
                .body();
        assertThat(adjusted.get("state").asString()).isEqualTo("CALCULATED");
        assertThat(adjusted.get("prices").get(0).get("version").asInt()).isEqualTo(2);

        var stale = ok(instruct(
                        trading, instruction(profile, "SET_MARKET_PRICES", traded("MANUAL", 0, "-105", "-115"))))
                .body();
        assertThat(stale.get("state").asString()).isEqualTo("REJECTED");
        assertThat(stale.get("refusalCode").asString()).isEqualTo("VERSION_CONFLICT");

        var history = ok(get(
                        trading,
                        OPERATIONS,
                        "/internal/v1/trading/history" + stack.scopeQuery() + "&marketId=" + total25 + "&limit=100"))
                .body()
                .get("instructions");
        assertThat(history.size()).isGreaterThanOrEqualTo(3);
        // By period, profile and source without naming a market; an unbounded question is refused.
        String since = "/internal/v1/trading/history" + stack.scopeQuery() + "&limit=100&from="
                + Instant.now().minusSeconds(3_600);
        var all = ok(get(trading, OPERATIONS, since)).body().get("instructions");
        assertThat(all.size()).isGreaterThanOrEqualTo(history.size());
        var oldest = history.get(0);
        String profiled = since + "&profileId=" + oldest.get("profileId").asString();
        assertThat(ok(get(trading, OPERATIONS, profiled)).body().get("instructions"))
                .allMatch(one -> one.get("profileId").equals(oldest.get("profileId")))
                .isNotEmpty();
        assertThat(ok(get(trading, OPERATIONS, since + "&source=trader")).body().get("instructions"))
                .isNotEmpty();
        assertThat(ok(get(trading, OPERATIONS, since + "&source=nobody")).body().get("instructions"))
                .isEmpty();
        assertThat(ok(get(trading, OPERATIONS, since + "&eventId=" + event))
                        .body()
                        .get("instructions"))
                .isNotEmpty();
        assertThat(ok(get(trading, OPERATIONS, since + "&until=" + Instant.now().minusSeconds(3_000)))
                        .body()
                        .get("instructions"))
                .isEmpty();
        assertThat(get(trading, OPERATIONS, "/internal/v1/trading/history" + stack.scopeQuery())
                        .status())
                .isEqualTo(400);
        var foreign = new LinkedHashMap<>(set);
        foreign.put("bookId", UUID.randomUUID());
        assertThat(instruct(trading, foreign).status()).isEqualTo(403);
    }

    @Test
    void anUnreachablePricingOwnerLeavesTheInstructionOpenUntilItIsRepeated() {
        var set = instruction(registeredProfile(), "SET_MARKET_PRICES", traded("MANUAL", 0, "-110", "-110"));
        String id;
        try (var cut = trading("http://127.0.0.1:1")) {
            var open = ok(instruct(cut, set)).body();
            assertThat(open.get("state").asString()).isEqualTo("RECEIVED");
            id = open.get("id").asString();
        }

        var decided = ok(instruct(trading, set)).body();
        assertThat(decided.get("id").asString()).isEqualTo(id);
        assertThat(decided.get("state").asString()).isEqualTo("CALCULATED");
    }

    @Test
    void aRefusedKeyStaysRefusedEvenWhenItWouldSucceedLater() {
        UUID profile = registeredProfile();
        var early = calculation("profileId", profile, "markets", List.of(traded("MANUAL", 1, "-105", "-115")));
        assertThat(calculate(early).code()).isEqualTo("VERSION_CONFLICT");
        ok(calculate(calculation("profileId", profile, "markets", List.of(traded("MANUAL", 0, "-110", "-110")))));

        assertThat(calculate(early).code()).isEqualTo("VERSION_CONFLICT");
        assertThat(ok(price(total25, profile, "")).body().get("version").asInt())
                .isEqualTo(1);
    }

    /** Forwards to pricing and then answers what a test says instead, as a lost or foreign answer would. */
    private static HttpServer between(AtomicReference<String> instead) throws IOException {
        return between(pricing, instead);
    }

    private static HttpServer between(ConfigurableApplicationContext owner, AtomicReference<String> instead)
            throws IOException {
        HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpClient client = HttpClient.newHttpClient();
        proxy.createContext("/", exchange -> {
            try {
                byte[] asked = exchange.getRequestBody().readAllBytes();
                var forwarded = client.send(
                        HttpRequest.newBuilder(URI.create(CatalogStack.url(owner) + exchange.getRequestURI()))
                                .header(
                                        "Authorization",
                                        exchange.getRequestHeaders().getFirst("Authorization"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofByteArray(asked))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                String other = instead.get();
                byte[] body = other == null ? forwarded.body() : other.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(other == null ? forwarded.statusCode() : 404, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        proxy.start();
        return proxy;
    }

    @Test
    void aLostAnswerAndAForeignNotFoundDecideNothingAndTheRepeatFindsTheOneGeneration() throws IOException {
        var instead = new AtomicReference<>("{\"code\":\"INVALID_REQUEST\",\"retryable\":false}");
        HttpServer proxy = between(instead);
        UUID profile = registeredProfile();
        var set = instruction(profile, "SET_MARKET_PRICES", traded("MANUAL", 0, "-110", "-110"));
        try (var through = trading("http://127.0.0.1:" + proxy.getAddress().getPort())) {
            // Pricing wrote the generation, but its answer never arrived.
            assertThat(ok(instruct(through, set)).body().get("state").asString())
                    .isEqualTo("RECEIVED");
            instead.set(null);
            var decided = ok(instruct(through, set)).body();

            assertThat(decided.get("state").asString()).isEqualTo("CALCULATED");
            assertThat(decided.get("prices").get(0).get("version").asInt()).isEqualTo(1);
            var read = ok(get(
                            through,
                            OPERATIONS,
                            "/internal/v1/trading/instructions/"
                                    + decided.get("id").asString() + stack.scopeQuery()))
                    .body();
            assertThat(read).isEqualTo(decided);
        } finally {
            proxy.stop(0);
        }
    }

    @Test
    void aGenerationAnswersItsWholeMemberSetToItsOwnScopeOnly() {
        UUID profile = registeredProfile();
        var written = ok(calculate(calculation(
                        "profileId", profile, "markets", List.of(modelled(total25, 0), modelled(total35, 0)))))
                .body();
        String path =
                "/internal/v1/price-generations/" + written.get("generationId").asString();

        var read = ok(get(pricing, OPERATIONS, path + stack.scopeQuery())).body();
        assertThat(read).isEqualTo(written);
        assertThat(read.get("batches")).hasSize(2);
        assertThat(get(pricing, OPERATIONS, "/internal/v1/price-generations/" + UUID.randomUUID() + stack.scopeQuery())
                        .status())
                .isEqualTo(404);
        assertThat(get(pricing, OPERATIONS, path + "?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID())
                        .status())
                .isEqualTo(403);
    }

    private static int board(String intent, Integer expected) {
        Map<String, Object> command = stack.command("intent", intent);
        if (expected != null) {
            command.put("expectedRevision", expected);
        }
        return ok(post(publication, OPERATIONS, "/internal/v1/board/events/" + event, command))
                .body()
                .get("revision")
                .asInt();
    }

    private static CatalogStack.Response publish(tools.jackson.databind.JsonNode generation, int board) {
        return post(
                publication,
                OPERATIONS,
                "/internal/v1/publications",
                stack.command(
                        "generationId", generation.get("generationId").asString(), "expectedBoardRevision", board));
    }

    private static tools.jackson.databind.JsonNode offer(UUID market, UUID profile) {
        return ok(get(
                        publication,
                        OPERATIONS,
                        "/internal/v1/offers/" + market + stack.scopeQuery() + "&profileId=" + profile))
                .body();
    }

    @Test
    void contradictingOrUnappliedMarketFactsKeepTheMarketFromBeingOffered() {
        var fixtures = new MarketFixtures(stack);
        // Lines that no model covers, priced by hand under the registered template.
        UUID contradicted = market(fixtures, totalTemplate, List.of(specifier("line", "4.5")), overUnder());
        UUID unapplied = market(fixtures, totalTemplate, List.of(specifier("line", "5.5")), overUnder());
        var facts = publication.getBean(com.ebenyra.marketpublication.application.MarketFactService.class);
        UUID profile = registeredProfile();
        int board = board("ON_BOARD", view());
        var first = ok(calculate(calculation("profileId", profile, "markets", List.of(typed(contradicted, 0)))))
                .body();
        ok(publish(first, board));

        // Two facts that state one revision differently: the offer goes down and nothing brings the market back.
        for (String said : List.of("one", "another")) {
            facts.marketStated(
                    new com.ebenyra.marketpublication.domain.Delivery(
                            UUID.randomUUID(),
                            "market-catalog",
                            "MarketDefined",
                            1,
                            "Market",
                            contradicted,
                            revision(contradicted),
                            stack.tenant,
                            null,
                            "{\"said\":\"" + said + "\"}"),
                    revision(contradicted));
        }
        assertThat(offer(contradicted, profile).get("cause").asString()).isEqualTo("MARKET_CONFLICT");
        long held = ok(control(contradicted, profile, "SUSPEND", null))
                .body()
                .get("revision")
                .asLong();
        assertThat(control(contradicted, profile, "RESUME", held).code()).isEqualTo("MARKET_QUARANTINED");
        var next = ok(calculate(calculation("profileId", profile, "markets", List.of(typed(contradicted, 1)))))
                .body();
        assertThat(publish(next, board).code()).isEqualTo("MARKET_QUARANTINED");

        // A fact that could not be applied refuses a command whose read of the market is older than it.
        var other = ok(calculate(calculation("profileId", profile, "markets", List.of(typed(unapplied, 0)))))
                .body();
        facts.distrustMarket(stack.tenant, unapplied, revision(unapplied) + 1L);
        assertThat(publish(other, board).code()).isEqualTo("MARKET_CHANGED");
        board("OFF_BOARD", null);
    }

    @Test
    void anOwnerTakesDownOnlyWhatDependsOnItAndIsRepeatedUntilAcknowledged() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "8.5")), overUnder());
        UUID profile = registeredProfile();
        var generation = ok(calculate(calculation("profileId", profile, "markets", List.of(typed(market, 0)))))
                .body();
        int board = board("ON_BOARD", view());
        ok(publish(generation, board));

        // A hand-typed price depends on no feed and no model.
        for (var unrelated : List.of(
                Map.entry("FeedDegraded", Map.of("providerId", "p", "streamId", "s")),
                Map.entry("ModelVersionRetired", Map.of("modelId", model.toString(), "version", 1)))) {
            String caller = unrelated.getKey().startsWith("Feed") ? "feed" : "model";
            assertThat(invalidate(caller, unrelated.getKey(), unrelated.getValue())
                            .status())
                    .isEqualTo(204);
        }
        assertThat(offer(market, profile).get("available").asBoolean()).isTrue();
        // An owner cannot state another's invalidation.
        assertThat(invalidate("feed", "PricingPolicyChanged", Map.of("policyVersion", 9))
                        .status())
                .isEqualTo(400);

        // S12 states its policy changes itself and repeats them until they are acknowledged.
        String acknowledged = "SELECT count(*) FROM outbox_invalidation";
        long before = CatalogStack.count("pricing_engine", acknowledged);
        try (var relaying = PricingEngineApplication.builder()
                .run(with(
                        pricingArguments,
                        "--ebenyra.invalidation.url=" + CatalogStack.url(publication),
                        "--ebenyra.invalidation.token=synthetic-pricing-invalidation-token",
                        "--ebenyra.invalidation.delay=200ms"))) {
            assertThat(relaying.isRunning()).isTrue();
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> CatalogStack.count("pricing_engine", acknowledged) > before);
        }
        // Version 1 is the policy in force, so the statement of it takes nothing down; a later one does.
        assertThat(offer(market, profile).get("available").asBoolean()).isTrue();
        assertThat(invalidate("pricing", "PricingPolicyChanged", Map.of("policyVersion", 2))
                        .status())
                .isEqualTo(204);
        assertThat(offer(market, profile).get("cause").asString()).isEqualTo("POLICY_CHANGED");
        assertThat(publish(generation, board).code()).isEqualTo("PRICE_INVALIDATED");
        CatalogStack.count(
                "market_publication", "WITH gone AS (DELETE FROM invalidation RETURNING 1) SELECT count(*) FROM gone");
        board("OFF_BOARD", null);
    }

    @Test
    void aDegradedFeedTakesDownWhatRestsOnItsQuoteAndARefusedFactHoldsNothingBack() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "9.5")), overUnder());
        UUID profile = registeredProfile();
        var reference = new LinkedHashMap<String, Object>(typed(market, 0));
        reference.put("strategy", "REFERENCE");
        reference.put("source", "provider");
        reference.put("quotedAt", java.time.Instant.now().toString());
        reference.put("quotedLine", "9.5");
        ok(calculate(calculation("profileId", profile, "markets", List.of(reference))));
        // One side changed by hand: the other side still comes from the reference.
        var adjusted = new LinkedHashMap<String, Object>(typed(market, 1));
        adjusted.put("strategy", "MANUAL_ONE_SIDE");
        adjusted.put("selections", List.of(selection("OUTCOME:OVER", "-115"), selection("OUTCOME:UNDER", null)));
        var derived = ok(calculate(calculation("profileId", profile, "markets", List.of(adjusted))))
                .body();
        int board = board("ON_BOARD", view());
        ok(publish(derived, board));

        assertThat(invalidate("feed", "FeedDegraded", Map.of("providerId", "provider", "streamId", "s"))
                        .status())
                .isEqualTo(204);
        assertThat(offer(market, profile).get("cause").asString()).isEqualTo("FEED_DEGRADED");
        assertThat(publish(derived, board).code()).isEqualTo("PRICE_INVALIDATED");
        long held = ok(control(market, profile, "SUSPEND", null))
                .body()
                .get("revision")
                .asLong();
        assertThat(control(market, profile, "RESUME", held).code()).isEqualTo("REPUBLISH_REQUIRED");

        var jdbc = pricing.getBean(org.springframework.jdbc.core.simple.JdbcClient.class);
        CatalogStack.count(
                "pricing_engine",
                "WITH gone AS (DELETE FROM outbox_invalidation RETURNING 1) SELECT count(*) FROM gone");
        List<UUID> sent = new java.util.ArrayList<>();
        var refused = new java.util.concurrent.atomic.AtomicBoolean();
        var relay = com.ebenyra.infrastructure.outbox.OutboxRelay.invalidations(
                jdbc,
                CatalogStack.JSON,
                (fact, record) -> {
                    if (refused.compareAndSet(false, true)) {
                        throw new IllegalStateException("refused");
                    }
                    sent.add(fact.eventId());
                },
                List.of("PriceVersionPublished"));
        long all = relay.unacknowledged();
        assertThatThrownBy(() -> relay.relayEach(1)).isInstanceOf(IllegalStateException.class);
        assertThat(sent).hasSize((int) all - 1);
        assertThat(relay.unacknowledged()).isEqualTo(1);
        relay.relayEach(100);
        assertThat(relay.unacknowledged()).isZero();

        CatalogStack.count(
                "market_publication", "WITH gone AS (DELETE FROM invalidation RETURNING 1) SELECT count(*) FROM gone");
        board("OFF_BOARD", null);
    }

    @Test
    void aRuleFollowsItsSourceUntilATraderOrALockStandsInTheWay() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "41.5")), overUnder());
        UUID profile = registeredProfile();
        UUID follower = registeredProfile();
        String scopes = stack.tenant + "/" + stack.book;
        int board = board("ON_BOARD", view());
        assertThat(board).isPositive();

        try (var feed = SportsFeedAdapterApplication.builder()
                        .run(CatalogStack.arguments(
                                "sports_feed_adapter",
                                WITHOUT_ORM,
                                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-feed-token"),
                                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes,
                                "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SHA256=" + sha("synthetic-follow-provider"),
                                "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SCOPES=" + scopes,
                                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                                "--EBENYRA_MARKETS_TOKEN=synthetic-feed-adapter-token"));
                var trader = trading(CatalogStack.url(pricing), "--EBENYRA_FEED_URL=" + CatalogStack.url(feed))) {
            var following = trader.getBean(FollowService.class);
            mapFeed(feed, market);
            var rule = rule(profile, 0, market, providerSource(), null);
            ok(post(trader, OPERATIONS, "/internal/v1/trading/follow-rules", rule));

            quote(feed, 1, "-110");
            following.follow();
            following.follow();
            assertThat(followed(profile)).isEqualTo(1);
            assertThat(offer(market, profile).get("available").asBoolean()).isTrue();

            // A book that follows this one gets its own price; a follower cannot be followed back.
            ok(post(
                    trader,
                    OPERATIONS,
                    "/internal/v1/trading/follow-rules",
                    rule(follower, 0, market, bookSource(profile), market)));
            following.follow();
            assertThat(followed(follower)).isEqualTo(1);
            assertThat(offer(market, follower).get("available").asBoolean()).isTrue();
            assertThat(post(
                                    trader,
                                    OPERATIONS,
                                    "/internal/v1/trading/follow-rules",
                                    rule(profile, 1, market, bookSource(follower), market))
                            .code())
                    .isEqualTo("FOLLOW_CYCLE");

            var locked = ok(post(trader, OPERATIONS, "/internal/v1/trading/locks", lock(profile, market, true, 0)))
                    .body();
            assertThat(locked.get("lock").get("revision").asLong()).isEqualTo(1);
            quote(feed, 2, "-115");
            following.follow();
            assertThat(followed(profile)).isEqualTo(1);
            assertThat(skips(profile, "LOCKED")).isEqualTo(1);

            // What was seen under the lock is not used after it.
            ok(post(trader, OPERATIONS, "/internal/v1/trading/locks", lock(profile, market, false, 1)));
            following.follow();
            assertThat(followed(profile)).isEqualTo(1);
            assertThat(skips(profile, "OBSERVED_BEFORE_UNLOCK")).isEqualTo(1);
            quote(feed, 3, "-120");
            following.follow();
            assertThat(followed(profile)).isEqualTo(2);

            // A trader's price is not overwritten by what was seen before it.
            quote(feed, 4, "-125");
            ok(post(
                    trader,
                    OPERATIONS,
                    "/internal/v1/trading/instructions",
                    stack.command(
                            "profileId",
                            profile,
                            "type",
                            "SET_MARKET_PRICES",
                            "policyVersion",
                            1,
                            "markets",
                            List.of(typed(market, (int) currentVersion(market, profile))),
                            "eventId",
                            event,
                            "expectedBoardRevision",
                            board)));
            following.follow();
            assertThat(followed(profile)).isEqualTo(2);
            assertThat(skips(profile, "SUPERSEDED_BY_TRADER")).isEqualTo(1);
            quote(feed, 5, "-130");
            following.follow();
            assertThat(followed(profile)).isEqualTo(3);
            assertThat(CatalogStack.count(
                            "trading_operations",
                            "SELECT count(*) FROM trading_instruction i JOIN trading_follow_instruction f "
                                    + "ON f.instruction_id = i.id WHERE f.profile_id = ? AND i.state <> 'APPLIED'",
                            profile))
                    .isZero();
        }
        board("OFF_BOARD", null);
    }

    @Test
    void aWithdrawnPublicationKeyCanNeverPublish() {
        Map<String, Object> request = stack.command("generationId", UUID.randomUUID(), "expectedBoardRevision", 1);
        String token = "synthetic-trading-invalidation-token";
        assertThat(post(publication, token, "/internal/v1/publications/withdrawals", request)
                        .code())
                .isEqualTo("WITHDRAWN");
        // The attempt that was still on its way meets the refusal.
        assertThat(post(publication, token, "/internal/v1/publications", request)
                        .code())
                .isEqualTo("WITHDRAWN");
    }

    @Test
    void theLinesOfAConfiguredFamilyAreMadePricedAndPublishedWithTheirMainLine() {
        UUID profile = registeredProfile();
        int board = board("ON_BOARD", view());
        familyConfig(profile, 0, true);

        var first = published(instruction(profile, "SET_MARKET_PRICES", typed(total25, 0)), board);
        var applied = ok(instruct(trading, first)).body();
        assertThat(applied.get("state").asString()).isEqualTo("APPLIED");
        // The main line, and one line made on each side of it without anyone naming it.
        assertThat(applied.get("prices").size()).isEqualTo(3);
        List<UUID> lines = new java.util.ArrayList<>();
        applied.get("prices").forEach(price -> {
            UUID market = UUID.fromString(price.get("marketId").asString());
            if (!market.equals(total25)) {
                lines.add(market);
            }
        });
        assertThat(ok(instruct(trading, first)).body()).isEqualTo(applied);

        // What is told of an alternate names its line and the main market of its family.
        assertThat(CatalogStack.count(
                        "market_publication",
                        "SELECT count(*) FROM outbox_event WHERE event_type = 'MarketOpened'"
                                + " AND payload->>'mainMarketId' = ? AND payload->>'line' IS NOT NULL",
                        total25.toString()))
                .isGreaterThanOrEqualTo(2);

        var stated = published(instruction(profile, "SET_MARKET_PRICES", typed(lines.getFirst(), 1)), board);
        assertThat(instruct(trading, stated).code()).isEqualTo("NOT_THE_MAIN_LINE");

        // The same markets take the next version, so no line is made twice.
        var again = ok(instruct(
                        trading, published(instruction(profile, "SET_MARKET_PRICES", typed(total25, 1)), board)))
                .body();
        assertThat(again.get("state").asString()).isEqualTo("APPLIED");
        again.get("prices").forEach(price -> {
            assertThat(price.get("version").asLong()).isEqualTo(2);
            UUID market = UUID.fromString(price.get("marketId").asString());
            assertThat(market.equals(total25) || lines.contains(market)).isTrue();
        });

        // A line goes down with its main line, and comes back only when both are published again.
        UUID alternate = lines.getFirst();
        long suspended = ok(control(total25, profile, "SUSPEND", null))
                .body()
                .get("revision")
                .asLong();
        assertThat(offer(alternate, profile).get("cause").asString()).isEqualTo("MAIN_NOT_OFFERED");
        assertThat(control(
                                alternate,
                                profile,
                                "RESUME",
                                offer(alternate, profile).get("revision").asLong())
                        .code())
                .isEqualTo("MAIN_NOT_OFFERED");
        ok(control(total25, profile, "RESUME", suspended));
        assertThat(offer(alternate, profile).get("available").asBoolean()).isFalse();

        // Moving the main line recalculates the line that was left and takes down the one now out of reach.
        assertThat(mainLine(profile).get("marketId").asString()).isEqualTo(total25.toString());
        var set = publishedPrice(profile, board, total25, 2);
        assertThat(ok(instruct(trading, set)).body().get("state").asString()).isEqualTo("APPLIED");
        UUID below = lines.stream()
                .filter(line -> line(line).equals("2"))
                .findFirst()
                .orElseThrow();
        UUID above = lines.stream()
                .filter(line -> line(line).equals("3"))
                .findFirst()
                .orElseThrow();
        var both = move(profile, board, total25, below, 1, typed(total25, 3), typed(below, 3));
        assertThat(instruct(trading, both).code()).isEqualTo("NOT_THE_MAIN_LINE");
        var moved = ok(instruct(trading, move(profile, board, total25, below, 1, typed(below, 3))))
                .body();
        assertThat(moved.get("state").asString()).isEqualTo("APPLIED");
        assertThat(moved.get("prices").size()).isEqualTo(3);
        assertThat(offer(total25, profile).get("available").asBoolean()).isTrue();
        assertThat(offer(above, profile).get("available").asBoolean()).isFalse();

        // A change of the configuration recalculates the family without anyone instructing it, and an old quote stays
        // as
        // old as it was.
        var recalculation = trading.getBean(com.ebenyra.tradingoperations.application.FamilyRecalculationService.class);
        var quoted = current(below, profile);
        recalculation.recalculate();
        assertThat(current(below, profile).get("version")).isEqualTo(quoted.get("version"));
        familyConfig(profile, 1, false);
        recalculation.recalculate();
        assertThat(current(below, profile).get("version").asLong())
                .isEqualTo(quoted.get("version").asLong() + 1);
        assertThat(current(below, profile).get("validUntil")).isEqualTo(quoted.get("validUntil"));
        assertThat(current(below, profile).get("strategy").asString()).isEqualTo("CARRIED");
        assertThat(offer(below, profile).get("available").asBoolean()).isTrue();
        assertThat(offer(total25, profile).get("available").asBoolean()).isFalse();
        board("OFF_BOARD", null);
    }

    @Test
    void aFamilyFollowsTheMainLineOfItsProviderWithoutAnyLineBeingMapped() {
        UUID profile = registeredProfile();
        board("ON_BOARD", view());
        familyConfig(profile, 0, true);
        String scopes = stack.tenant + "/" + stack.book;

        try (var feed = SportsFeedAdapterApplication.builder()
                        .run(CatalogStack.arguments(
                                "sports_feed_adapter",
                                WITHOUT_ORM,
                                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-feed-token"),
                                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes,
                                "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SHA256=" + sha("synthetic-follow-provider"),
                                "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SCOPES=" + scopes,
                                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                                "--EBENYRA_MARKETS_TOKEN=synthetic-feed-adapter-token"));
                var trader = trading(CatalogStack.url(pricing), "--EBENYRA_FEED_URL=" + CatalogStack.url(feed))) {
            var following = trader.getBean(FollowService.class);
            mapFeed(feed, total25, "moving", "total-moving", true);
            var rule = rule(profile, 0, total25, movingSource(), null);
            @SuppressWarnings("unchecked")
            var controlled = (Map<String, Object>) ((List<?>) rule.get("markets")).getFirst();
            controlled.put("followsLine", true);
            controlled.put("bounds", Map.of("lowest", "0.5", "highest", "6.5", "largestStep", "1"));
            ok(post(trader, OPERATIONS, "/internal/v1/trading/follow-rules", rule));

            quote(feed, "moving", "total-moving", 1, "-110", "2.5");
            following.follow();
            assertThat(followed(profile)).isEqualTo(1);
            assertThat(mainLine(profile).get("marketId").asString()).isEqualTo(total25.toString());
            // A reader of the anchor's own line never sees what moves the main line around it.
            assertThat(ok(get(
                                    feed,
                                    OPERATIONS,
                                    "/internal/v1/feed/markets/" + total25 + "/proposals" + stack.scopeQuery()))
                            .body()
                            .toString())
                    .doesNotContain("total-moving");

            // A lost decimal point goes nowhere and leaves no market behind.
            long markets = CatalogStack.count(
                    "market_catalog", "SELECT count(*) FROM market WHERE tenant_id = ?", stack.tenant);
            quote(feed, "moving", "total-moving", 2, "-110", "25");
            following.follow();
            assertThat(skips(profile, "LINE_OUT_OF_BOUNDS")).isEqualTo(1);
            assertThat(CatalogStack.count(
                            "market_catalog", "SELECT count(*) FROM market WHERE tenant_id = ?", stack.tenant))
                    .isEqualTo(markets);

            quote(feed, "moving", "total-moving", 3, "-110", "2");
            following.follow();
            assertThat(followed(profile)).isEqualTo(2);
            UUID moved = UUID.fromString(mainLine(profile).get("marketId").asString());
            assertThat(line(moved)).isEqualTo("2");
            assertThat(offer(moved, profile).get("available").asBoolean()).isTrue();
            assertThat(current(moved, profile).get("strategy").asString()).isEqualTo("REFERENCE");
            // The line that was the main one is now an alternate of the new one.
            assertThat(current(total25, profile).get("strategy").asString()).isEqualTo("DERIVED");
            assertThat(offer(total25, profile).get("available").asBoolean()).isTrue();

            // Around a whole line with these odds no alternate can be calculated: none stays on offer at an old price.
            quote(feed, "moving", "total-moving", 4, "-110", "3");
            following.follow();
            assertThat(line(UUID.fromString(mainLine(profile).get("marketId").asString())))
                    .isEqualTo("3");
            assertThat(offer(total25, profile).get("available").asBoolean()).isFalse();
            assertThat(offer(moved, profile).get("available").asBoolean()).isFalse();
        }
        board("OFF_BOARD", null);
    }

    private static JsonNode current(UUID market, UUID profile) {
        return ok(get(
                        pricing,
                        OPERATIONS,
                        "/internal/v1/prices/" + market + stack.scopeQuery() + "&profileId=" + profile))
                .body();
    }

    private static String line(UUID market) {
        var view = ok(get(stack.markets, OPERATIONS, "/internal/v1/markets/" + market + stack.scopeQuery()))
                .body();
        for (JsonNode specifier : view.get("specifiers")) {
            if ("line".equals(specifier.get("name").asString())) {
                return new java.math.BigDecimal(specifier.get("value").asString())
                        .stripTrailingZeros()
                        .toPlainString();
            }
        }
        throw new AssertionError("A market without a line");
    }

    private static void familyConfig(UUID profile, int expected, boolean enabled) {
        var config = stack.command(
                "profileId",
                profile,
                "marketId",
                total25,
                "expectedVersion",
                expected,
                "enabled",
                enabled,
                "above",
                1,
                "below",
                1,
                "increment",
                "0.5",
                "modelId",
                model);
        config.remove("idempotencyKey");
        ok(post(trading, OPERATIONS, "/internal/v1/trading/derivative-families", config));
    }

    @Test
    void aTraderVersionsTheConfigurationOfAFamily() {
        UUID profile = registeredProfile();
        var config = stack.command(
                "profileId",
                profile,
                "marketId",
                total25,
                "expectedVersion",
                0,
                "enabled",
                true,
                "above",
                3,
                "below",
                2,
                "increment",
                "0.5",
                "modelId",
                model);
        config.remove("idempotencyKey");
        String path = "/internal/v1/trading/derivative-families";

        assertThat(ok(post(trading, OPERATIONS, path, config))
                        .body()
                        .get("version")
                        .asLong())
                .isEqualTo(1);
        assertThat(post(trading, OPERATIONS, path, config).code()).isEqualTo("STALE_VERSION");
        // Any market of the family names it.
        assertThat(ok(get(
                                trading,
                                OPERATIONS,
                                path + stack.scopeQuery() + "&profileId=" + profile + "&marketId=" + total35))
                        .body()
                        .get("above")
                        .asInt())
                .isEqualTo(3);
        config.put("expectedVersion", 1);
        config.put("increment", "0.3");
        assertThat(post(trading, OPERATIONS, path, config).code()).isEqualTo("INVALID_FAMILY");
    }

    @Test
    void theNewestApprovedVersionThatCoversARevisionIsNamedAndNoOther() {
        int revision = new EventFixtures(stack).revision(event);
        String path = "/internal/v1/models/" + model + "/covering" + stack.scopeQuery() + "&eventRevision=";

        assertThat(ok(get(models, OPERATIONS, path + revision))
                        .body()
                        .get("version")
                        .asInt())
                .isEqualTo(1);
        assertThat(get(models, OPERATIONS, path + (revision + 1)).code()).isEqualTo("COVERAGE_MISMATCH");
    }

    @Test
    void theTradingServiceCreatesMarketsAndChangesNothingElseInTheCatalog() {
        var markets = new MarketFixtures(stack);
        String trader = "synthetic-trading-markets-token";

        var created = ok(post(
                        stack.markets,
                        trader,
                        "/internal/v1/markets",
                        markets.marketBody(
                                event,
                                totalTemplate,
                                "REGULATION",
                                List.of(specifier("line", "43.5")),
                                overUnder(),
                                true)))
                .body();

        assertThat(post(
                                stack.markets,
                                trader,
                                "/internal/v1/markets/" + created.get("id").asString() + "/archive",
                                stack.command(
                                        "expectedRevision",
                                        created.get("revision").asInt()))
                        .status())
                .isEqualTo(403);
    }

    private static void mapFeed(ConfigurableApplicationContext feed, UUID market) {
        mapFeed(feed, market, "followed", "total-125", false);
    }

    private static void mapFeed(
            ConfigurableApplicationContext feed, UUID market, String stream, String external, boolean followsLine) {
        Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("providerId", "synthetic-reference-a");
        mapping.put("streamId", stream);
        mapping.put("externalEventId", "fixture-follow");
        mapping.put("externalMarketId", external);
        mapping.put("followsLine", followsLine);
        mapping.put("version", 1);
        mapping.put("marketId", market);
        mapping.put("marketRevision", revision(market));
        mapping.put("eventId", event);
        mapping.put("eventRevision", 0);
        mapping.put("selections", Map.of("over", "OUTCOME:OVER", "under", "OUTCOME:UNDER"));
        ok(post(
                feed,
                OPERATIONS,
                "/internal/v1/feed/mappings",
                Map.of("tenantId", stack.tenant, "bookId", stack.book, "reason", "synthetic", "mapping", mapping)));
    }

    private static void quote(ConfigurableApplicationContext feed, long sequence, String over) {
        quote(feed, "followed", "total-125", sequence, over, null);
    }

    private static void quote(
            ConfigurableApplicationContext feed,
            String stream,
            String external,
            long sequence,
            String over,
            String mainLine) {
        java.time.Instant now = java.time.Instant.now();
        Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("schemaVersion", mainLine == null ? 1 : 2);
        if (mainLine != null) {
            proposal.put("mainLine", mainLine);
        }
        proposal.put("providerId", "synthetic-reference-a");
        proposal.put("tenantId", stack.tenant);
        proposal.put("bookId", stack.book);
        proposal.put("streamId", stream);
        proposal.put("messageId", stream + "-" + sequence);
        proposal.put("sequence", sequence);
        proposal.put("cursor", Long.toString(sequence));
        proposal.put("observedAt", now.toString());
        proposal.put("expiresAt", now.plusSeconds(45).toString());
        proposal.put("externalEventId", "fixture-follow");
        proposal.put("externalMarketId", external);
        proposal.put("oddsFormat", "AMERICAN");
        proposal.put(
                "selections",
                List.of(
                        Map.of("externalSelectionId", "over", "odds", over),
                        Map.of("externalSelectionId", "under", "odds", "-105")));
        proposal.put("reason", "synthetic");
        ok(post(feed, "synthetic-follow-provider", "/v1/partner/odds/proposals", proposal));
    }

    private static Map<String, Object> movingSource() {
        return Map.of("kind", "PROVIDER", "providerId", "synthetic-reference-a", "streamId", "moving");
    }

    private static Map<String, Object> providerSource() {
        return Map.of("kind", "PROVIDER", "providerId", "synthetic-reference-a", "streamId", "followed");
    }

    private static Map<String, Object> bookSource(UUID profile) {
        return Map.of("kind", "BOOK", "bookId", stack.book, "profileId", profile, "eventId", event);
    }

    private static Map<String, Object> rule(
            UUID profile, long expected, UUID market, Map<String, Object> source, UUID sourceMarket) {
        Map<String, Object> controlled = new LinkedHashMap<>();
        controlled.put("marketId", market);
        controlled.put("marketRevision", revision(market));
        controlled.put("sourceMarketId", sourceMarket);
        Map<String, Object> rule = stack.command(
                "profileId",
                profile,
                "eventId",
                event,
                "expectedVersion",
                expected,
                "active",
                true,
                "source",
                source,
                "markets",
                List.of(controlled),
                "policyVersion",
                1,
                "durationSeconds",
                3600);
        rule.remove("idempotencyKey");
        return rule;
    }

    private static Map<String, Object> lock(UUID profile, UUID market, boolean locked, long expected) {
        Map<String, Object> command = stack.command(
                "profileId", profile,
                "marketId", market,
                "locked", locked,
                "durationSeconds", 600,
                "expectedRevision", expected);
        command.remove("idempotencyKey");
        return command;
    }

    private static long followed(UUID profile) {
        return CatalogStack.count(
                "trading_operations", "SELECT count(*) FROM trading_follow_instruction WHERE profile_id = ?", profile);
    }

    private static long skips(UUID profile, String code) {
        return CatalogStack.count(
                "trading_operations",
                "SELECT count(*) FROM trading_follow_skip WHERE profile_id = ? AND code = ?",
                profile,
                code);
    }

    private static long currentVersion(UUID market, UUID profile) {
        return ok(get(
                        pricing,
                        OPERATIONS,
                        "/internal/v1/prices/" + market + stack.scopeQuery() + "&profileId=" + profile))
                .body()
                .get("version")
                .asLong();
    }

    @Test
    void aTradingSuspensionTakesTheOfferDownAndLiftingItReopensNothing() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "10.5")), overUnder());
        UUID profile = registeredProfile();
        var generation = ok(calculate(calculation("profileId", profile, "markets", List.of(typed(market, 0)))))
                .body();
        int board = board("ON_BOARD", view());
        ok(publish(generation, board));

        try (var trader = trading(
                CatalogStack.url(pricing),
                "--ebenyra.invalidation.url=" + CatalogStack.url(publication),
                "--ebenyra.invalidation.token=synthetic-trading-invalidation-token",
                "--ebenyra.invalidation.delay=200ms")) {
            Map<String, Object> hold = new LinkedHashMap<>();
            hold.put("tenantId", stack.tenant);
            hold.put("bookId", stack.book);
            hold.put("profileId", profile);
            hold.put("marketId", market);
            hold.put("suspended", true);
            hold.put("expectedVersion", 0);
            hold.put("reason", "news");
            var held = ok(post(trader, OPERATIONS, "/internal/v1/trading/suspensions", hold))
                    .body();
            assertThat(ok(post(trader, OPERATIONS, "/internal/v1/trading/suspensions", hold))
                            .body())
                    .isEqualTo(held);
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> !offer(market, profile).get("available").asBoolean());
            assertThat(offer(market, profile).get("cause").asString()).isEqualTo("TRADING_SUSPENDED");
            long revision = offer(market, profile).get("revision").asLong();
            assertThat(control(market, profile, "RESUME", revision).code()).isEqualTo("TRADING_SUSPENDED");
            assertThat(publish(generation, board).code()).isEqualTo("TRADING_SUSPENDED");

            // A restored publication service has lost the hold; forgetting the acknowledgements states it again.
            CatalogStack.count(
                    "market_publication",
                    "WITH gone AS (DELETE FROM trading_suspension RETURNING 1) SELECT count(*) FROM gone");
            CatalogStack.count(
                    "trading_operations",
                    "WITH gone AS (DELETE FROM outbox_invalidation RETURNING 1) SELECT count(*) FROM gone");
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> CatalogStack.count(
                                    "market_publication",
                                    "SELECT count(*) FROM trading_suspension WHERE market_id = ? AND suspended",
                                    market)
                            > 0);
            assertThat(ok(get(
                                    trader,
                                    OPERATIONS,
                                    "/internal/v1/trading/suspensions" + stack.scopeQuery() + "&profileId=" + profile
                                            + "&marketId=" + market))
                            .body()
                            .get("version")
                            .asLong())
                    .isEqualTo(1);
            var lift = new LinkedHashMap<>(hold);
            lift.put("suspended", false);
            lift.put("expectedVersion", 1);
            ok(post(trader, OPERATIONS, "/internal/v1/trading/suspensions", lift));
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> CatalogStack.count(
                                    "market_publication",
                                    "SELECT count(*) FROM trading_suspension WHERE market_id = ? AND NOT suspended",
                                    market)
                            > 0);
            assertThat(offer(market, profile).get("available").asBoolean()).isFalse();
            long again = ok(control(market, profile, "SUSPEND", null))
                    .body()
                    .get("revision")
                    .asLong();
            ok(control(market, profile, "RESUME", again));
        }
        board("OFF_BOARD", null);
    }

    @Test
    void aLiftThatOvertakesItsSuspensionStillTakesTheOfferDown() {
        var fixtures = new MarketFixtures(stack);
        UUID market = market(fixtures, totalTemplate, List.of(specifier("line", "11.5")), overUnder());
        UUID profile = registeredProfile();
        var generation = ok(calculate(calculation("profileId", profile, "markets", List.of(typed(market, 0)))))
                .body();
        int board = board("ON_BOARD", view());
        ok(publish(generation, board));

        assertThat(invalidate(
                                "trading",
                                "TradingSuspensionChanged",
                                Map.of("profileId", profile, "marketId", market, "suspended", false, "version", 2))
                        .status())
                .isEqualTo(204);
        assertThat(offer(market, profile).get("cause").asString()).isEqualTo("TRADING_SUSPENDED");
        board("OFF_BOARD", null);
    }

    @Test
    void aNewerPriceLocksOnlyTheOfferItSupersedes() {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        var fixtures = new MarketFixtures(stack);
        UUID repriced = market(fixtures, totalTemplate, List.of(specifier("line", "6.5")), overUnder());
        UUID kept = market(fixtures, totalTemplate, List.of(specifier("line", "7.5")), overUnder());
        UUID profile = registeredProfile();
        var generation = ok(calculate(
                        calculation("profileId", profile, "markets", List.of(typed(repriced, 0), typed(kept, 0)))))
                .body();
        ok(publish(generation, board("ON_BOARD", view())));

        var consuming = with(publicationArguments, bootstrap);
        try (var relaying = PricingEngineApplication.builder()
                        .run(with(pricingArguments, bootstrap, "--ebenyra.broker.relay=true"));
                var consumer = MarketPublicationApplication.builder().run(consuming)) {
            assertThat(consumer.isRunning()).isTrue();
            assertThat(relaying.isRunning()).isTrue();
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .until(() -> CatalogStack.count(
                                    "market_publication",
                                    "SELECT count(*) FROM consumer_position"
                                            + " WHERE consumer = 'market-publication-prices-1'")
                            > 0);
            // A refused calculation changes nothing.
            assertThat(calculate(calculation("profileId", profile, "markets", List.of(typed(repriced, 7))))
                            .status())
                    .isEqualTo(409);
            assertThat(offer(repriced, profile).get("available").asBoolean()).isTrue();
            ok(calculate(calculation("profileId", profile, "markets", List.of(typed(repriced, 1)))));
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .until(() -> !offer(repriced, profile).get("available").asBoolean());
            assertThat(offer(repriced, profile).get("cause").asString()).isEqualTo("PRICE_SUPERSEDED");
            assertThat(offer(kept, profile).get("available").asBoolean()).isTrue();

            // Two facts that state one version differently take the offer down, and it cannot be resumed.
            var facts = publication.getBean(com.ebenyra.marketpublication.application.PriceFactService.class);
            UUID price = com.ebenyra.common.domain.identity.DerivedId.of(
                    "market-price", stack.tenant, stack.book, profile, kept);
            for (String said : List.of("one", "another")) {
                facts.priceStated(
                        new com.ebenyra.marketpublication.domain.Delivery(
                                UUID.randomUUID(),
                                "pricing-engine",
                                "PriceVersionPublished",
                                1,
                                "MarketPrice",
                                price,
                                1,
                                stack.tenant,
                                stack.book,
                                "{\"said\":\"" + said + "\"}"),
                        profile,
                        kept,
                        1);
            }
            assertThat(offer(kept, profile).get("cause").asString()).isEqualTo("PRICE_CONFLICT");
            long held = ok(control(kept, profile, "SUSPEND", null))
                    .body()
                    .get("revision")
                    .asLong();
            assertThat(control(kept, profile, "RESUME", held).code()).isEqualTo("PRICE_QUARANTINED");
        }
        board("OFF_BOARD", null);
    }

    private static CatalogStack.Response invalidate(String owner, String type, Object payload) {
        Map<String, Object> statement = new LinkedHashMap<>();
        statement.put("eventId", UUID.randomUUID());
        statement.put("eventType", type);
        statement.put("tenantId", stack.tenant);
        statement.put("bookId", stack.book);
        statement.put("recordedAt", java.time.OffsetDateTime.now().toString());
        statement.put("payload", payload);
        return post(publication, "synthetic-" + owner + "-invalidation-token", "/internal/v1/invalidations", statement);
    }

    private static String[] with(String[] base, String... extra) {
        return java.util.stream.Stream.concat(java.util.Arrays.stream(base), java.util.Arrays.stream(extra))
                .toArray(String[]::new);
    }

    @Test
    void anArchivedMarketTakesItsOfferDownThroughTheBroker() {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        var fixtures = new MarketFixtures(stack);
        UUID total55 = market(fixtures, totalTemplate, List.of(specifier("line", "0.5")), overUnder());
        UUID profile = registeredProfile();
        var generation = ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total55, 0)))))
                .body();
        int revision = view();
        ok(publish(generation, board("ON_BOARD", revision)));
        assertThat(offer(total55, profile).get("available").asBoolean()).isTrue();

        var consuming = java.util.stream.Stream.concat(
                        java.util.Arrays.stream(publicationArguments), java.util.stream.Stream.of(bootstrap))
                .toArray(String[]::new);
        try (var relaying = stack.startMarkets(
                        CatalogStack.url(stack.catalog),
                        CatalogStack.url(stack.events),
                        bootstrap,
                        "--ebenyra.broker.relay=true");
                var consumer = MarketPublicationApplication.builder().run(consuming)) {
            assertThat(consumer.isRunning()).isTrue();
            assertThat(relaying.isRunning()).isTrue();
            // Recovery at the first start finds the offer as the owner has it.
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .until(() -> CatalogStack.count(
                                    "market_publication",
                                    "SELECT count(*) FROM consumer_position"
                                            + " WHERE consumer = 'market-publication-markets-1'")
                            > 0);
            assertThat(offer(total55, profile).get("available").asBoolean()).isTrue();

            ok(fixtures.change(total55, "archive", revision(total55)));
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .until(() -> !offer(total55, profile).get("available").asBoolean());
            assertThat(offer(total55, profile).get("cause").asString()).isEqualTo("MARKET_CHANGED");
        }
        board("OFF_BOARD", null);
    }

    @Test
    void aGenerationIsOfferedAsAWholeAndNeverMixedWithAnotherAndTakingOffLocksIt() {
        UUID profile = registeredProfile();
        var first = ok(calculate(calculation(
                        "profileId", profile, "markets", List.of(modelled(total25, 0), modelled(total35, 0)))))
                .body();
        int revision = view();
        assertThat(publish(first, revision).code()).isEqualTo("EVENT_NOT_OFFERED");
        var early = stack.command(
                "generationId", first.get("generationId").asString(), "expectedBoardRevision", revision + 1);
        assertThat(post(publication, OPERATIONS, "/internal/v1/publications", early)
                        .code())
                .isEqualTo("REVISION_CONFLICT");
        revision = board("ON_BOARD", revision);
        // A refused key keeps its answer, so that an attempt still on its way cannot succeed after it.
        assertThat(post(publication, OPERATIONS, "/internal/v1/publications", early)
                        .code())
                .isEqualTo("REVISION_CONFLICT");

        var command =
                stack.command("generationId", first.get("generationId").asString(), "expectedBoardRevision", revision);
        var receipt = ok(post(publication, OPERATIONS, "/internal/v1/publications", command))
                .body();
        assertThat(receipt.get("opened").asInt()).isEqualTo(2);
        assertThat(offer(total25, profile).get("available").asBoolean()).isTrue();
        assertThat(publish(first, revision).code()).isEqualTo("STALE_PRICE");

        var narrower = ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total25, 1)))))
                .body();
        assertThat(publish(first, revision).code()).isEqualTo("PRICE_SUPERSEDED");
        assertThat(ok(publish(narrower, revision)).body().get("suspended").asInt())
                .isEqualTo(1);
        assertThat(offer(total25, profile).get("priceVersion").asInt()).isEqualTo(2);
        // A retry of the first publication answers as it did and changes nothing.
        assertThat(ok(post(publication, OPERATIONS, "/internal/v1/publications", command))
                        .body())
                .isEqualTo(receipt);
        assertThat(offer(total25, profile).get("priceVersion").asInt()).isEqualTo(2);
        var left = offer(total35, profile);
        assertThat(left.get("cause").asString()).isEqualTo("SUPERSEDED_GENERATION");
        assertThat(left.get("available").asBoolean()).isFalse();

        // A trader's hold stays through a new publication until it is resumed; closing is final.
        long held = ok(control(total25, profile, "SUSPEND", null))
                .body()
                .get("revision")
                .asLong();
        var again = ok(publish(
                        ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total25, 2)))))
                                .body(),
                        revision))
                .body();
        assertThat(again.get("held").asInt()).isEqualTo(1);
        assertThat(offer(total25, profile).get("available").asBoolean()).isFalse();
        assertThat(control(total25, profile, "RESUME", held).code()).isEqualTo("REVISION_CONFLICT");
        ok(control(
                total25,
                profile,
                "RESUME",
                offer(total25, profile).get("revision").asLong()));
        assertThat(offer(total25, profile).get("available").asBoolean()).isTrue();
        ok(control(
                total35,
                profile,
                "CLOSE",
                offer(total35, profile).get("revision").asLong()));
        assertThat(control(total35, profile, "SUSPEND", null).code()).isEqualTo("MARKET_CLOSED");

        // Another calculation of the same event locks what it does not cover, though they share no market.
        var other = ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total15, 0)))))
                .body();
        assertThat(ok(publish(other, revision)).body().get("suspended").asInt()).isEqualTo(1);
        assertThat(offer(total25, profile).get("available").asBoolean()).isFalse();
        var open = ok(publish(
                        ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total25, 3)))))
                                .body(),
                        revision))
                .body();
        assertThat(open.get("opened").asInt()).isEqualTo(1);
        int off = board("OFF_BOARD", null);
        assertThat(offer(total25, profile).get("available").asBoolean()).isFalse();
        var last = ok(calculate(calculation("profileId", profile, "markets", List.of(modelled(total25, 4)))))
                .body();
        assertThat(publish(last, revision).code()).isEqualTo("REVISION_CONFLICT");
        assertThat(publish(last, off).code()).isEqualTo("EVENT_NOT_OFFERED");
        // Putting the event back on does not bring the old offer back.
        board("ON_BOARD", off);
        assertThat(offer(total25, profile).get("available").asBoolean()).isFalse();
        obeysTheFactContract();
        var contract = published();
        assertThat(contract.check("pricing-engine")).contains("PriceVersionPublished", "PricingPolicyChanged");
        assertThat(contract.check("trading-operations")).contains("TradingInstructionDecided", "MainLineChanged");
        assertThat(contract.check("probability-model")).contains("ModelVersionApproved");
        // Every offer fact says what the market is defined as, also after a suspension and a resume.
        assertThat(CatalogStack.count(
                        "market_publication",
                        "SELECT count(*) FROM outbox_event WHERE aggregate_type = 'MarketOffer'"
                                + " AND (payload->>'sportId' IS NULL OR payload->>'templateId' IS NULL OR payload->>'templateRevision' IS NULL"
                                + " OR payload->>'periodCode' IS NULL)"))
                .isZero();

        var shown = ok(get(publication, OPERATIONS, "/internal/v1/board/snapshot" + stack.scopeQuery() + "&limit=50"))
                .body()
                .toString();
        assertThat(shown).contains("\"american\"").contains(event.toString()).doesNotContain("fairShare");
        assertThat(shown).contains("\"periodCode\":\"REGULATION\"").contains(totalTemplate.toString());

        // After contradicting facts not even a refused publication makes the event visible again.
        var facts = publication.getBean(com.ebenyra.marketpublication.application.OwnerFactService.class);
        for (String payload : new String[] {"{\"n\":1}", "{\"n\":2}"}) {
            facts.eventStated(
                    new com.ebenyra.marketpublication.domain.Delivery(
                            UUID.randomUUID(),
                            "event-lifecycle",
                            "EventSuspended",
                            1,
                            "Event",
                            event,
                            99,
                            stack.tenant,
                            null,
                            payload),
                    event,
                    "SCHEDULED",
                    99);
        }
        assertThat(publish(last, off).code()).isEqualTo("EVENT_QUARANTINED");
        assertThat(ok(get(publication, OPERATIONS, "/internal/v1/board/events/" + event + stack.scopeQuery()))
                        .body()
                        .get("visibility")
                        .asString())
                .isEqualTo("NONE");
        // A consumer of the facts learns that the authority was withdrawn.
        assertThat(CatalogStack.count(
                        "market_publication",
                        "SELECT count(*) FROM (SELECT payload FROM outbox_event WHERE event_type = 'EventBoardChanged'"
                                + " AND payload ->> 'eventId' = ? ORDER BY sequence DESC LIMIT 1) latest"
                                + " WHERE latest.payload -> 'authorityUntil' IS NULL",
                        event.toString()))
                .isEqualTo(1);
    }

    private static FactContract published() {
        try {
            return FactContract.published();
        } catch (java.io.IOException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static void obeysTheFactContract() {
        try (var connection = CatalogStack.connect("market_publication", "owner");
                var statement = connection.createStatement();
                var rows = statement.executeQuery(
                        "SELECT event_type, schema_version, aggregate_type, payload::text FROM outbox_event")) {
            var contract = FactContract.published();
            var seen = new java.util.HashSet<String>();
            while (rows.next()) {
                seen.add(rows.getString(1));
                assertThat(contract.problems(
                                "market-publication",
                                rows.getString(1),
                                rows.getInt(2),
                                rows.getString(3),
                                CatalogStack.JSON.readTree(rows.getString(4))))
                        .isEmpty();
            }
            assertThat(seen)
                    .contains("EventBoardChanged", "MarketOpened", "MarketResumed", "MarketSuspended", "MarketClosed");
        } catch (java.sql.SQLException | java.io.IOException failed) {
            throw new IllegalStateException(failed);
        }
    }

    private static CatalogStack.Response control(UUID market, UUID profile, String action, Long expected) {
        Map<String, Object> command = stack.command("profileId", profile, "action", action);
        if (expected != null) {
            command.put("expectedRevision", expected);
        }
        return post(publication, OPERATIONS, "/internal/v1/offers/" + market, command);
    }

    private static int view() {
        return ok(get(publication, OPERATIONS, "/internal/v1/board/events/" + event + stack.scopeQuery()))
                .body()
                .get("revision")
                .asInt();
    }

    /** A fixture of its own with one total line and a model, so that what a test does to it reaches no other. */
    private record Fixture(UUID event, UUID total, UUID model) {}

    private static Fixture fixture() {
        var events = new EventFixtures(stack);
        var markets = new MarketFixtures(stack);
        String code = "F" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        var game = markets.game(events, totalsSport, code);
        UUID total = UUID.fromString(ok(markets.market(markets.marketBody(
                        game.event(),
                        totalTemplate,
                        "REGULATION",
                        List.of(specifier("line", "2.5")),
                        overUnder(),
                        true)))
                .body()
                .get("id")
                .asString());
        UUID own =
                UUID.fromString(ok(post(models, OPERATIONS, "/internal/v1/models", stack.command("name", "synthetic")))
                        .body()
                        .get("modelId")
                        .asString());
        approveVersion(
                own,
                1,
                totalsSport,
                game.event(),
                events.revision(game.event()),
                game.league().home(),
                game.league().away());
        return new Fixture(game.event(), total, own);
    }

    private static CatalogStack.Response boardOf(UUID fixture, String intent, Integer expected) {
        Map<String, Object> command = stack.command("intent", intent);
        if (expected != null) {
            command.put("expectedRevision", expected);
        }
        return post(publication, OPERATIONS, "/internal/v1/board/events/" + fixture, command);
    }

    private static Map<String, Object> publishedOn(Fixture on, Map<String, Object> command, int board) {
        command.put("eventId", on.event());
        command.put("expectedBoardRevision", board);
        return command;
    }

    private static List<CatalogStack.Response> race(List<java.util.concurrent.Callable<CatalogStack.Response>> calls)
            throws Exception {
        List<CatalogStack.Response> answers = new java.util.ArrayList<>();
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (var answer : threads.invokeAll(calls)) {
                answers.add(answer.get());
            }
        }
        return answers;
    }

    @Test
    void instructionsAndPublicationsThatRaceLeaveOneWholeAndNewestOffer() throws Exception {
        var on = fixture();
        int board =
                ok(boardOf(on.event(), "ON_BOARD", 0)).body().get("revision").asInt();

        // Instructions for one event at once: one is carried out, none twice and none half.
        UUID profile = registeredProfile();
        List<java.util.concurrent.Callable<CatalogStack.Response>> racing = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            var command = publishedOn(on, instruction(profile, "SET_MARKET_PRICES", typed(on.total(), 0)), board);
            racing.add(() -> instruct(trading, command));
        }
        var answers = race(racing);
        assertThat(answers).extracting(CatalogStack.Response::status).containsOnly(200, 409);
        assertThat(answers)
                .filteredOn(answer -> answer.status() == 200
                        && "APPLIED".equals(answer.body().get("state").asString()))
                .hasSize(1);
        assertThat(answers)
                .filteredOn(answer -> answer.status() == 200)
                .allSatisfy(answer ->
                        assertThat(answer.body().get("state").asString()).isIn("APPLIED", "REJECTED"));
        assertThat(currentVersion(on.total(), profile)).isEqualTo(1);
        assertThat(offer(on.total(), profile).get("priceVersion").asInt()).isEqualTo(1);
        assertThat(offer(on.total(), profile).get("available").asBoolean()).isTrue();

        // Two calculations published at once, each several times: each is published once and one is left open.
        var fixtures = new MarketFixtures(stack);
        UUID other = UUID.fromString(ok(fixtures.market(fixtures.marketBody(
                        on.event(), totalTemplate, "REGULATION", List.of(specifier("line", "3.5")), overUnder(), true)))
                .body()
                .get("id")
                .asString());
        UUID direct = UUID.randomUUID();
        var one = ok(calculate(calculation("profileId", direct, "markets", List.of(typed(on.total(), 0)))))
                .body();
        var two = ok(calculate(calculation("profileId", direct, "markets", List.of(typed(other, 0)))))
                .body();
        racing.clear();
        for (int i = 0; i < 8; i++) {
            var generation = i % 2 == 0 ? one : two;
            racing.add(() -> publish(generation, board));
        }
        answers = race(racing);
        assertThat(answers).extracting(CatalogStack.Response::status).containsOnly(200, 409);
        assertThat(answers).filteredOn(answer -> answer.status() == 200).hasSize(2);
        assertThat(List.of(on.total(), other))
                .filteredOn(market -> offer(market, direct).get("available").asBoolean())
                .hasSize(1);

        // A publication of the earlier price against an instruction that replaces it: the newer one stays.
        for (int version = 1; version <= 3; version++) {
            var earlier = ok(calculate(calculation(
                            "profileId",
                            profile,
                            "markets",
                            List.of(typed(on.total(), Math.toIntExact(currentVersion(on.total(), profile)))))))
                    .body();
            int expected = Math.toIntExact(currentVersion(on.total(), profile));
            var command =
                    publishedOn(on, instruction(profile, "SET_MARKET_PRICES", typed(on.total(), expected)), board);
            var both = race(List.of(() -> publish(earlier, board), () -> instruct(trading, command)));
            assertThat(both.get(1).status()).isEqualTo(200);
            assertThat(both.get(1).body().get("state").asString()).isEqualTo("APPLIED");
            assertThat(offer(on.total(), profile).get("priceVersion").asInt()).isEqualTo(expected + 1);
            assertThat(offer(on.total(), profile).get("available").asBoolean()).isTrue();
        }
        ok(boardOf(on.event(), "OFF_BOARD", board));
    }

    @Test
    void aGeneratedFamilyIsToldLiveThroughAMainLineMoveAShrinkingAndACancellation() throws Exception {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        var on = fixture();
        UUID lowest;
        // The view shows the book's MAIN profile only.
        UUID profile = ExperienceView.MAIN;
        mainProfile();
        configure(profile, on, 0, 1, 1);

        try (var events = stack.startEvents(CatalogStack.url(stack.catalog), bootstrap, "--ebenyra.broker.relay=true");
                var relaying = MarketPublicationApplication.builder()
                        .run(with(publicationArguments, bootstrap, "--ebenyra.broker.relay=true"));
                var experience = ExperienceView.start(
                        stack,
                        bootstrap,
                        "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication),
                        "--ebenyra.experience.grouping.markets[3].sport-id=" + totalsSport,
                        "--ebenyra.experience.grouping.markets[3].template-id=" + totalTemplate,
                        "--ebenyra.experience.grouping.markets[3].template-revision=1",
                        "--ebenyra.experience.grouping.markets[3].period-code=REGULATION",
                        "--ebenyra.experience.grouping.markets[3].group=MAIN");
                var live = LiveClient.gateway(CatalogStack.url(experience))) {
            assertThat(relaying.isRunning()).isTrue();
            int board = ok(boardOf(on.event(), "ON_BOARD", 0))
                    .body()
                    .get("revision")
                    .asInt();
            var first = ok(instruct(
                            trading,
                            publishedOn(on, instruction(profile, "SET_MARKET_PRICES", typed(on.total(), 0)), board)))
                    .body();
            assertThat(first.get("state").asString()).isEqualTo("APPLIED");
            assertThat(first.get("prices").size()).isEqualTo(3);
            UUID below = lineOf(first, "2");
            UUID above = lineOf(first, "3");

            String markets = "/v1/events/" + on.event() + "/markets" + stack.scopeQuery();
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .untilAsserted(
                            () -> assertThat(player(experience, markets).body().path("data"))
                                    .hasSize(3));
            var read = player(experience, markets).body();
            assertFamily(read.get("data"), on.total(), Set.of(below, above));
            var card = player(experience, "/v1/events/" + on.event() + stack.scopeQuery())
                    .body();
            assertThat(card.get("mainMarkets")).hasSize(1);
            assertThat(card.get("mainMarkets").get(0))
                    .isEqualTo(byMarket(read.get("data")).get(on.total().toString()));
            assertThat(player(experience, "/v1/markets/" + above + "/prices" + stack.scopeQuery())
                            .body()
                            .get("data"))
                    .isEqualTo(byMarket(read.get("data")).get(above.toString()));

            try (var client = new LiveClient(
                    live,
                    experience,
                    stack,
                    "event.markets",
                    "{\"eventId\":\"" + on.event() + "\"}",
                    read.get("streamCursor").asString())) {
                client.next("SUBSCRIBED");

                // The main line moves: the line that was left becomes a derived one and the line now out of reach is
                // withdrawn.
                var move = publishedOn(
                        on,
                        instruction(
                                profile,
                                "MOVE_MAIN_LINE",
                                typed(below, Math.toIntExact(currentVersion(below, profile)))),
                        board);
                var line = new java.util.HashMap<String, Object>();
                line.put("fromMarketId", on.total());
                line.put("toMarketId", below);
                line.put("expectedRevision", 1);
                move.put("mainLine", line);
                var moved = ok(instruct(trading, move)).body();
                assertThat(moved.get("state").asString()).isEqualTo("APPLIED");
                lowest = lineOf(moved, "1.5");

                var told = until(client, data -> {
                    var found = byMarket(data);
                    return open(data).size() == 3 && open(data).contains(below) && found.containsKey(lowest.toString());
                });
                assertFamily(openOnly(told), below, Set.of(on.total(), lowest));
                var left = byMarket(told).get(above.toString());
                assertThat(left.get("locked").asBoolean()).isTrue();
                assertThat(left.get("freshness").asString()).isEqualTo("STALE");
                agreesWithTheRead(experience, markets, told);

                // A trader holds the line above the new main line before the family loses it.
                ok(control(on.total(), profile, "SUSPEND", null));

                // The family loses its lines above: the line there is withdrawn and the rest stays one family.
                configure(profile, on, 1, 0, 1);
                var shrunk = ok(instruct(
                                trading,
                                publishedOn(
                                        on,
                                        instruction(
                                                profile,
                                                "SET_MARKET_PRICES",
                                                typed(below, Math.toIntExact(currentVersion(below, profile)))),
                                        board)))
                        .body();
                assertThat(shrunk.get("state").asString()).isEqualTo("APPLIED");
                assertThat(shrunk.get("prices").size()).isEqualTo(2);
                told = until(
                        client,
                        data -> open(data).equals(Set.of(below, lowest))
                                && "NOT_APPLICABLE"
                                        .equals(byMarket(data)
                                                .get(on.total().toString())
                                                .get("lineRole")
                                                .asString()));
                var summaries = player(experience, "/v1/events/" + on.event() + stack.scopeQuery())
                        .body()
                        .get("mainMarkets");
                assertThat(byMarket(summaries)).containsOnlyKeys(below.toString());
                assertFamily(openOnly(told), below, Set.of(lowest));
                agreesWithTheRead(experience, markets, told);

                // The fixture is cancelled while the family is on offer.
                var sport = new EventFixtures(stack);
                ok(post(
                        events,
                        OPERATIONS,
                        "/internal/v1/events/" + on.event() + "/status",
                        stack.command("expectedRevision", sport.revision(on.event()), "status", "CANCELLED")));
                var gone = client.next("DELTA");
                while (gone.get("changes").isEmpty()
                        || !gone.get("changes").get(0).get("event").isNull()) {
                    gone = client.next("DELTA");
                }
                assertThat(gone.get("changes").get(0).get("eventId").asString())
                        .isEqualTo(on.event().toString());
            }

            assertThat(player(experience, markets).status()).isEqualTo(404);
            // The main line and the derived line that were on offer, and the two that were withdrawn before.
            for (UUID member : List.of(below, lowest, on.total(), above)) {
                assertThat(player(experience, "/v1/markets/" + member + "/prices" + stack.scopeQuery())
                                .status())
                        .isEqualTo(404);
                assertThat(offer(member, profile).get("available").asBoolean()).isFalse();
            }
            // Terminal: with the board's current revision, neither an instruction nor the board brings it back.
            int now = ok(get(publication, OPERATIONS, "/internal/v1/board/events/" + on.event() + stack.scopeQuery()))
                    .body()
                    .get("revision")
                    .asInt();
            var after = instruct(
                    trading,
                    publishedOn(
                            on,
                            instruction(
                                    profile,
                                    "SET_MARKET_PRICES",
                                    typed(below, Math.toIntExact(currentVersion(below, profile))),
                                    typed(lowest, Math.toIntExact(currentVersion(lowest, profile)))),
                            now));
            assertThat(after.status() == 200
                            && "APPLIED".equals(after.body().get("state").asString()))
                    .as(after.body().toString())
                    .isFalse();
            assertThat(boardOf(on.event(), "ON_BOARD", now).code()).isEqualTo("EVENT_CLOSED");
            assertThat(offer(below, profile).get("available").asBoolean()).isFalse();
            assertThat(offer(lowest, profile).get("available").asBoolean()).isFalse();
        }
    }

    @Test
    void theMainLineIsTheOneTradingPublishedWhateverIsOpenRefusedOrRepeated() throws Exception {
        String broker = System.getenv("EBENYRA_TEST_BROKER");
        assertThat(broker).as("the gate runs a broker").isNotNull();
        String bootstrap = "--ebenyra.broker.bootstrap=" + broker;
        var on = fixture();
        var fixtures = new MarketFixtures(stack);
        UUID other = UUID.fromString(ok(fixtures.market(fixtures.marketBody(
                        on.event(), totalTemplate, "REGULATION", List.of(specifier("line", "3.5")), overUnder(), true)))
                .body()
                .get("id")
                .asString());
        UUID profile = ExperienceView.MAIN;
        mainProfile();
        var instead = new AtomicReference<String>();
        HttpServer proxy = between(publication, instead);

        try (var events = stack.startEvents(CatalogStack.url(stack.catalog), bootstrap, "--ebenyra.broker.relay=true");
                var relaying = MarketPublicationApplication.builder()
                        .run(with(publicationArguments, bootstrap, "--ebenyra.broker.relay=true"));
                var experience = ExperienceView.start(
                        stack,
                        bootstrap,
                        "--EBENYRA_BOARD_URL=" + CatalogStack.url(publication),
                        "--ebenyra.experience.grouping.markets[3].sport-id=" + totalsSport,
                        "--ebenyra.experience.grouping.markets[3].template-id=" + totalTemplate,
                        "--ebenyra.experience.grouping.markets[3].template-revision=1",
                        "--ebenyra.experience.grouping.markets[3].period-code=REGULATION",
                        "--ebenyra.experience.grouping.markets[3].group=MAIN");
                var through = trading(
                        CatalogStack.url(pricing),
                        "--EBENYRA_PUBLICATION_URL=http://127.0.0.1:"
                                + proxy.getAddress().getPort());
                var live = LiveClient.gateway(CatalogStack.url(experience))) {
            assertThat(events.isRunning() && relaying.isRunning()).isTrue();
            int board = ok(boardOf(on.event(), "ON_BOARD", 0))
                    .body()
                    .get("revision")
                    .asInt();
            String markets = "/v1/events/" + on.event() + "/markets" + stack.scopeQuery();

            // Two lines priced directly, and nothing has said which of them is the main one.
            var direct = ok(instruct(
                            trading,
                            publishedOn(
                                    on,
                                    instruction(profile, "SET_MARKET_PRICES", typed(on.total(), 0), typed(other, 0)),
                                    board)))
                    .body();
            assertThat(direct.get("state").asString()).isEqualTo("APPLIED");
            roles(experience, markets, Map.of(on.total(), "NOT_APPLICABLE", other, "NOT_APPLICABLE"));
            assertThat(pointers(profile, on)).isEmpty();

            // The first publication of the configured family is its initial assignment.
            configure(profile, on, 0, 1, 1);
            var first = ok(instruct(
                            trading,
                            publishedOn(on, instruction(profile, "SET_MARKET_PRICES", typed(on.total(), 1)), board)))
                    .body();
            assertThat(first.get("state").asString()).isEqualTo("APPLIED");
            UUID below = lineOf(first, "2");
            UUID above = lineOf(first, "3");
            var initial = Map.of(on.total(), "PRIMARY", below, "DERIVED", above, "DERIVED", other, "NOT_APPLICABLE");
            var read = roles(experience, markets, initial);
            assertPointer(profile, on, on.total(), 1);

            // A publication that is refused changes neither owner's answer.
            var refused = moveOn(on, profile, board + 9, on.total(), below, 1);
            assertThat(ok(instruct(trading, refused)).body().get("state").asString())
                    .isEqualTo("FAILED");
            assertPointer(profile, on, on.total(), 1);
            roles(experience, markets, initial);

            try (var client = new LiveClient(
                    live,
                    experience,
                    stack,
                    "event.markets",
                    "{\"eventId\":\"" + on.event() + "\"}",
                    read.get("streamCursor").asString())) {
                client.next("SUBSCRIBED");

                // The previous primary is suspended when the line moves, and the publisher's answer is lost.
                ok(control(on.total(), profile, "SUSPEND", null));
                var move = moveOn(on, profile, board, on.total(), below, 1);
                instead.set("{}");
                var waiting = ok(instruct(through, move)).body();
                assertThat(waiting.get("state").asString()).isEqualTo("PUBLICATION_PENDING");
                assertPointer(profile, on, on.total(), 1);
                until(
                        client,
                        data -> "PRIMARY"
                                .equals(byMarket(data)
                                        .get(below.toString())
                                        .get("lineRole")
                                        .asString()));
                UUID lowest = lineOf(waiting, "1.5");

                var moved = Map.of(
                        on.total(),
                        "DERIVED",
                        below,
                        "PRIMARY",
                        lowest,
                        "DERIVED",
                        above,
                        "NOT_APPLICABLE",
                        other,
                        "NOT_APPLICABLE");
                var shown = roles(experience, markets, moved).get("data");
                assertThat(byMarket(shown)
                                .get(on.total().toString())
                                .get("mainMarketId")
                                .asString())
                        .isEqualTo(below.toString());

                // Asked again under its key, the publication answers what it did and states nothing anew.
                long stated = mainLineRevision(on);
                instead.set(null);
                assertThat(ok(instruct(through, move)).body().get("state").asString())
                        .isEqualTo("APPLIED");
                assertPointer(profile, on, below, 2);
                assertThat(mainLineRevision(on)).isEqualTo(stated);
                read = roles(experience, markets, moved);

                // Everything goes down and comes back: the main line stays the main line.
                ok(control(below, profile, "SUSPEND", null));
                offered(experience, markets, Set.of());
                // The main line is still the main line. With nothing open, the lines that were left behind before can
                // no longer be told from the others of the family, and none of them reads as primary. A line that no
                // publication ever named as one of the family has no role.
                roles(
                        experience,
                        markets,
                        Map.of(
                                on.total(),
                                "DERIVED",
                                below,
                                "PRIMARY",
                                lowest,
                                "DERIVED",
                                above,
                                "DERIVED",
                                other,
                                "NOT_APPLICABLE"));
                ok(control(
                        below,
                        profile,
                        "RESUME",
                        offer(below, profile).get("revision").asLong()));
                offered(experience, markets, Set.of(below));
                roles(experience, markets, moved);
                var seen = until(client, data -> open(data).equals(Set.of(below)));
                agreesWithTheRead(experience, markets, seen);
                var card = player(experience, "/v1/events/" + on.event() + stack.scopeQuery())
                        .body()
                        .get("mainMarkets");
                assertThat(byMarket(card)).containsOnlyKeys(below.toString());
                assertThat(card.get(0)).isEqualTo(byMarket(seen).get(below.toString()));
            }

            // A view built again from the publication owner's snapshot says the same.
            var before = player(experience, markets).body().get("data");
            experience
                    .getBean(com.ebenyra.experiencequery.application.RebuildService.class)
                    .rebuild();
            assertThat(player(experience, markets).body().get("data")).isEqualTo(before);

            // The publication owner takes no earlier or second main line.
            var calculated = ok(instruct(
                            trading,
                            instruction(
                                    profile,
                                    "SET_MARKET_PRICES",
                                    typed(below, Math.toIntExact(currentVersion(below, profile))))))
                    .body();
            String family = pointers(profile, on).get(0).get("familyId").asString();
            var expected = Map.of("STALE_MAIN_LINE", 1, "MAIN_LINE_CONFLICT", 2);
            String owner = "synthetic-trading-invalidation-token";
            expected.forEach((code, revision) -> {
                var command = stating(calculated, board, family, on.total(), revision, on.total());
                assertThat(post(publication, owner, "/internal/v1/publications", command)
                                .code())
                        .isEqualTo(code);
            });
            // Only trading states main lines, and only of markets of the event it publishes.
            var forged = stating(calculated, board, family, below, 9, below);
            assertThat(post(publication, OPERATIONS, "/internal/v1/publications", forged)
                            .status())
                    .isEqualTo(403);
            var foreign = stating(calculated, board, family, below, 9, below, total25);
            assertThat(post(publication, owner, "/internal/v1/publications", foreign)
                            .code())
                    .isEqualTo("MAIN_LINE_CONFLICT");
            assertThat(player(experience, markets).body().get("data")).isEqualTo(before);
        } finally {
            proxy.stop(0);
        }
    }

    private static Map<String, Object> stating(
            JsonNode calculated, int board, String family, UUID main, int revision, UUID... members) {
        Map<String, Object> command = stack.command(
                "generationId", calculated.get("generationId").asString(), "expectedBoardRevision", board);
        command.put(
                "mainLines",
                List.of(Map.of(
                        "familyId", family, "marketId", main, "revision", revision, "marketIds", List.of(members))));
        return command;
    }

    private static Map<String, Object> moveOn(Fixture on, UUID profile, int board, UUID from, UUID to, int expected) {
        var move = publishedOn(
                on,
                instruction(profile, "MOVE_MAIN_LINE", typed(to, Math.toIntExact(currentVersion(to, profile)))),
                board);
        move.put("mainLine", Map.of("fromMarketId", from, "toMarketId", to, "expectedRevision", expected));
        return move;
    }

    private static JsonNode pointers(UUID profile, Fixture on) {
        return ok(get(
                        trading,
                        OPERATIONS,
                        "/internal/v1/trading/main-lines" + stack.scopeQuery() + "&profileId=" + profile + "&eventId="
                                + on.event()))
                .body()
                .get("data");
    }

    private static void assertPointer(UUID profile, Fixture on, UUID market, int revision) {
        var pointers = pointers(profile, on);
        assertThat(pointers).hasSize(1);
        assertThat(pointers.get(0).get("marketId").asString()).isEqualTo(market.toString());
        assertThat(pointers.get(0).get("revision").asInt()).isEqualTo(revision);
    }

    private static long mainLineRevision(Fixture on) {
        return CatalogStack.count(
                "market_publication", "SELECT revision FROM main_line WHERE event_id = ?", on.event());
    }

    private static void offered(ConfigurableApplicationContext experience, String path, Set<UUID> wanted) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(60))
                .untilAsserted(
                        () -> assertThat(open(player(experience, path).body().path("data")))
                                .isEqualTo(wanted));
    }

    /** Waits for the view to give each market its role, and answers that read. */
    private static JsonNode roles(ConfigurableApplicationContext experience, String path, Map<UUID, String> wanted) {
        var read = new AtomicReference<JsonNode>();
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(60))
                .untilAsserted(() -> {
                    var body = player(experience, path).body();
                    var found = byMarket(body.path("data"));
                    assertThat(found.keySet())
                            .containsExactlyInAnyOrderElementsOf(
                                    wanted.keySet().stream().map(UUID::toString).toList());
                    wanted.forEach((market, role) -> assertThat(
                                    found.get(market.toString()).get("lineRole").asString())
                            .as(market + " " + body)
                            .isEqualTo(role));
                    read.set(body);
                });
        return read.get();
    }

    /** The profile that the view shows, registered by whichever test needs it first. */
    private static void mainProfile() {
        var registered = post(trading, OPERATIONS, PROFILES, lineProfile(ExperienceView.MAIN, "ALTERNATE", true, 0));
        assertThat(registered.status()).as(registered.body().toString()).isIn(200, 409);
    }

    private static Map<String, Object> publishedPrice(UUID profile, int board, UUID market, int expected) {
        return published(instruction(profile, "SET_MARKET_PRICES", typed(market, expected)), board);
    }

    private static void configure(UUID profile, Fixture on, int expected, int above, int below) {
        var config = stack.command(
                "profileId",
                profile,
                "marketId",
                on.total(),
                "expectedVersion",
                expected,
                "enabled",
                true,
                "above",
                above,
                "below",
                below,
                "increment",
                "0.5",
                "modelId",
                on.model());
        config.remove("idempotencyKey");
        ok(post(trading, OPERATIONS, "/internal/v1/trading/derivative-families", config));
    }

    private static UUID lineOf(JsonNode instruction, String line) {
        for (JsonNode price : instruction.get("prices")) {
            UUID market = UUID.fromString(price.get("marketId").asString());
            if (line(market).equals(line)) {
                return market;
            }
        }
        throw new AssertionError("No price for line " + line);
    }

    private static CatalogStack.Response player(ConfigurableApplicationContext experience, String path) {
        return get(experience, ExperienceView.PLAYER, path);
    }

    private static Map<String, JsonNode> byMarket(JsonNode markets) {
        Map<String, JsonNode> found = new java.util.HashMap<>();
        markets.forEach(market -> found.put(market.get("marketId").asString(), market));
        return found;
    }

    private static Set<UUID> open(JsonNode markets) {
        return markets.valueStream()
                .filter(market -> !market.get("locked").asBoolean())
                .map(market -> UUID.fromString(market.get("marketId").asString()))
                .collect(java.util.stream.Collectors.toSet());
    }

    private static JsonNode openOnly(JsonNode markets) {
        var shown = CatalogStack.JSON.createArrayNode();
        markets.valueStream()
                .filter(market -> !market.get("locked").asBoolean())
                .forEach(shown::add);
        return shown;
    }

    private static void assertFamily(JsonNode markets, UUID main, Set<UUID> derived) {
        var found = byMarket(markets);
        assertThat(found).hasSize(derived.size() + 1);
        assertThat(found.get(main.toString()).get("lineRole").asString()).isEqualTo("PRIMARY");
        assertThat(found.get(main.toString()).get("group").asString()).isEqualTo("MAIN");
        assertThat(found.get(main.toString()).get("mainMarketId").isNull()).isTrue();
        derived.forEach(line -> {
            assertThat(found.get(line.toString()).get("lineRole").asString()).isEqualTo("DERIVED");
            assertThat(found.get(line.toString()).get("group").asString()).isEqualTo("MAIN");
            assertThat(found.get(line.toString()).get("mainMarketId").asString())
                    .isEqualTo(main.toString());
        });
    }

    /**
     * Reads frames until the markets of one match. No frame on the way may show prices of two calculations or two main
     * lines as on offer.
     */
    private static JsonNode until(LiveClient client, java.util.function.Predicate<JsonNode> wanted)
            throws InterruptedException {
        while (true) {
            for (JsonNode change : client.next("DELTA").get("changes")) {
                JsonNode data = change.path("markets").path("data");
                if (data.isMissingNode()) {
                    continue;
                }
                var unlocked = data.valueStream()
                        .filter(market -> !market.get("locked").asBoolean())
                        .toList();
                assertThat(unlocked.stream()
                                .map(market -> market.get("generationId").asString())
                                .distinct())
                        .hasSizeLessThanOrEqualTo(1);
                assertThat(unlocked.stream()
                                .filter(market ->
                                        "PRIMARY".equals(market.get("lineRole").asString())))
                        .hasSizeLessThanOrEqualTo(1);
                if (wanted.test(data)) {
                    return data;
                }
            }
        }
    }

    private static void agreesWithTheRead(ConfigurableApplicationContext experience, String path, JsonNode frame) {
        assertThat(byMarket(frame))
                .isEqualTo(byMarket(player(experience, path).body().get("data")));
    }
}
