package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.ok;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.experiencequery.application.ProjectionService;
import com.ebenyra.experiencequery.application.TickerService;
import com.ebenyra.experiencequery.application.port.TradingFeed;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Delivery;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.FeedTransition;
import com.ebenyra.experiencequery.domain.MarketType;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.experiencequery.domain.TickerEntry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/** What S35 shows for facts that arrive late, early, between two others or contradicting. Facts are applied directly. */
class ExperienceQueryIT {

    private static CatalogStack stack;
    private static ConfigurableApplicationContext experience;
    private static ProjectionService projection;

    private final Instant soon = Instant.now().plus(1, ChronoUnit.HOURS);
    private final Instant past = Instant.now().minus(1, ChronoUnit.HOURS);

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        experience = ExperienceView.start(stack);
        projection = experience.getBean(ProjectionService.class);
        // Another test class may have left the shared view closed by a rebuild that failed on purpose.
        try (var connection = CatalogStack.connect("experience_query", "app");
                var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE projection_state SET phase = 'ACTIVE'");
        } catch (java.sql.SQLException failed) {
            throw new IllegalStateException(failed);
        }
    }

    @AfterAll
    static void stop() {
        experience.close();
        stack.close();
    }

    private Delivery delivery(String type, UUID aggregate, long version, String content) {
        return new Delivery(
                UUID.randomUUID(),
                "market-publication",
                type,
                1,
                "synthetic",
                aggregate,
                version,
                stack.tenant,
                stack.book,
                "{\"content\":\"" + content + "\"}");
    }

    private void card(UUID event, int ownerRevision, UUID sport, Instant start) {
        var store = experience.getBean(com.ebenyra.experiencequery.application.port.CardStore.class);
        var ref = new EventCard.Ref(sport, 1);
        var card = new EventCard(event, ownerRevision, ref, null, null, start, java.util.List.of());
        var names = java.util.Map.of(new EventCard.Named(EventCard.Kind.SPORT, ref), "Sport " + sport);
        experience
                .getBean(com.ebenyra.common.application.ports.UnitOfWork.class)
                .run(() -> store.keep(
                        new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book), card, names));
    }

    private void board(UUID event, long revision, String intent, Instant until) {
        card(event, 1, UUID.nameUUIDFromBytes("sport".getBytes(java.nio.charset.StandardCharsets.UTF_8)), null);
        projection.boardChanged(
                delivery("EventBoardChanged", event, revision, intent + until),
                new BoardRow(event, revision, intent, "SCHEDULED", 1, until));
    }

    private void board(UUID event, long revision, String intent, Instant until, int ownerRevision) {
        projection.boardChanged(
                delivery("EventBoardChanged", event, revision, intent + until),
                new BoardRow(event, revision, intent, "SCHEDULED", ownerRevision, until));
    }

    private void offer(UUID event, UUID profile, UUID market, long revision, String state, UUID generation) {
        projection.offered(
                delivery("MarketOpened", market, revision, state + generation),
                new OfferRow(
                        event,
                        profile,
                        market,
                        revision,
                        state,
                        1,
                        generation,
                        1,
                        1,
                        soon,
                        List.of(new OfferRow.Selection("HOME", "+100", "2.00")),
                        null,
                        null,
                        null,
                        null),
                null);
    }

    @Test
    void theTickerNamesWhoChangedAPriceWhicheverArrivesFirstAndNobodyForAnotherCause() {
        var scope = new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book);
        var store = experience.getBean(com.ebenyra.experiencequery.application.port.TickerStore.class);
        UUID profile = UUID.randomUUID();
        UUID market = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        UUID known = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        var told = new java.util.ArrayList<FeedTransition>();
        var ticker = new TickerService(
                store,
                (of, since, after) -> told.stream()
                        .filter(one -> one.sequence() > after)
                        .limit(TradingFeed.PAGE)
                        .toList(),
                experience.getBean(com.ebenyra.common.application.ports.UnitOfWork.class),
                java.time.Clock.systemUTC());

        // The instruction is read before its fact arrives.
        told.add(calculated(1, profile, market, event, known, "trader-one", "+100"));
        ticker.read(scope);
        publish(event, profile, market, 1, "OPEN", known, 1, "+100");
        // The next fact arrives before its instruction is read.
        publish(event, profile, market, 2, "OPEN", late, 2, "-120");
        told.add(calculated(2, profile, market, event, late, "trader-two", "-120"));
        ticker.read(scope);
        ticker.read(scope);
        // A backlog of more than one page and one transaction is worked off.
        for (int i = 3; i < 250; i++) {
            told.add(calculated(i, profile, UUID.randomUUID(), event, UUID.randomUUID(), "trader-three", "+100"));
        }
        ticker.read(scope);
        assertThat(entries(market)).hasSize(5);
        // All of it arrived, over more than one page.
        assertThat(told.stream()
                        .skip(2)
                        .filter(one -> !entries(one.markets().get(0).marketId()).isEmpty()))
                .hasSize(247);
        // A hold changes the state and no price version.
        publish(event, profile, market, 3, "SUSPENDED", late, 2, "-120");

        var entries = entries(market);
        assertThat(entries)
                .extracting(entry -> entry.kind() + " " + entry.actor())
                .containsExactly(
                        "CALCULATED trader-one",
                        "PUBLISHED trader-one",
                        "PUBLISHED null",
                        "ATTRIBUTION trader-two",
                        "CALCULATED trader-two",
                        "PUBLISHED null");
        assertThat(entries.get(2).oldOdds().get(0).american()).isEqualTo("+100");
        assertThat(entries.get(2).newOdds().get(0).american()).isEqualTo("-120");
        assertThat(entries.get(3).refersTo()).isEqualTo(entries.get(2).sequence());
        assertThat(entries.get(5).cause()).isEqualTo("synthetic-hold");
        assertThat(entries.get(5).offerState()).isEqualTo("SUSPENDED");
    }

    private FeedTransition calculated(
            long sequence, UUID profile, UUID market, UUID event, UUID generation, String actor, String american) {
        return new FeedTransition(
                sequence,
                "CALCULATED",
                null,
                Instant.now(),
                UUID.randomUUID(),
                profile,
                event,
                actor,
                "synthetic",
                generation,
                List.of(new FeedTransition.Market(
                        market,
                        "MANUAL",
                        null,
                        null,
                        event,
                        null,
                        List.of(new OfferRow.Selection("HOME", american, "2.00")),
                        true)));
    }

    private void publish(
            UUID event,
            UUID profile,
            UUID market,
            long revision,
            String state,
            UUID generation,
            long priceVersion,
            String american) {
        projection.offered(
                delivery("MarketOpened", market, revision, state + generation),
                new OfferRow(
                        event,
                        profile,
                        market,
                        revision,
                        state,
                        1,
                        generation,
                        priceVersion,
                        1,
                        soon,
                        List.of(new OfferRow.Selection("HOME", american, "2.00")),
                        null,
                        null,
                        null,
                        null),
                "SUSPENDED".equals(state) ? "synthetic-hold" : null);
    }

    private java.util.List<TickerEntry> entries(UUID market) {
        var entries = new java.util.ArrayList<TickerEntry>();
        try (var connection = CatalogStack.connect("experience_query", "owner");
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT sequence, content FROM ticker_entry ORDER BY sequence")) {
            while (rows.next()) {
                var entry = CatalogStack.JSON.readValue(rows.getString("content"), TickerEntry.class);
                if (market.equals(entry.marketId())) {
                    entries.add(new TickerEntry(
                            rows.getLong("sequence"),
                            entry.kind(),
                            entry.eventId(),
                            entry.profileId(),
                            entry.marketId(),
                            entry.oldLine(),
                            entry.newLine(),
                            entry.oldOdds(),
                            entry.newOdds(),
                            entry.offerState(),
                            entry.instructionState(),
                            entry.code(),
                            entry.source(),
                            entry.strategy(),
                            entry.actor(),
                            entry.reason(),
                            entry.cause(),
                            entry.instructionId(),
                            entry.generationId(),
                            entry.priceVersion(),
                            entry.refersTo(),
                            entry.at(),
                            entry.timeSource()));
                }
            }
        } catch (java.sql.SQLException failed) {
            throw new IllegalStateException(failed);
        }
        return entries;
    }

    @Test
    void onlyALiveStaffSessionReadsTheTickerAndARestartedStreamAsksForANewSnapshot() {
        var staffBook = CatalogStack.post(experience, ExperienceView.OPERATOR, "/v1/staff/realtime/sessions", book());
        // A player's credential opens no staff session and reads no ticker.
        assertThat(CatalogStack.post(experience, ExperienceView.PLAYER, "/v1/staff/realtime/sessions", book())
                        .status())
                .isEqualTo(403);
        assertThat(CatalogStack.get(experience, ExperienceView.PLAYER, "/v1/staff/trading/ticker" + stack.scopeQuery())
                        .status())
                .isEqualTo(403);
        var staff = CatalogStack.ok(redeem(
                        ExperienceView.REALTIME, staffBook.body().get("ticket").asString()))
                .body();
        assertThat(staff.get("audience").asString()).isEqualTo("STAFF");
        var player = CatalogStack.ok(redeem(
                        ExperienceView.REALTIME, openSession().get("ticket").asString()))
                .body();
        assertThat(player.get("audience").asString()).isEqualTo("PLAYER");
        String staffId = staff.get("sessionId").asString();
        String playerId = player.get("sessionId").asString();

        var latest = CatalogStack.ok(CatalogStack.get(
                        experience, ExperienceView.OPERATOR, "/v1/staff/trading/ticker" + stack.scopeQuery()))
                .body();
        String cursor = latest.get("cursor").asString();
        UUID market = UUID.randomUUID();
        publish(UUID.randomUUID(), UUID.randomUUID(), market, 1, "OPEN", UUID.randomUUID(), 1, "+100");

        var read = CatalogStack.ok(tickerRead(cursor, staffId, playerId)).body();
        assertThat(read.get("liveSessions").size()).isOne();
        assertThat(read.get("liveSessions").get(0).asString()).isEqualTo(staffId);
        assertThat(read.get("entries").toString()).contains(market.toString());
        assertThat(CatalogStack.ok(tickerRead(cursor, playerId))
                        .body()
                        .get("entries")
                        .size())
                .isZero();

        CatalogStack.post(
                experience, ExperienceView.OPERATOR, "/v1/staff/realtime/sessions/" + staffId + "/revocation", book());
        var after = CatalogStack.ok(tickerRead(cursor, staffId)).body();
        assertThat(after.get("liveSessions").size()).isZero();
        assertThat(after.get("entries").size()).isZero();

        var ticker = experience.getBean(TickerService.class);
        var rebuilt = experience.getBean(com.ebenyra.experiencequery.application.RebuildService.class);
        assertThat(ticker).isNotNull();
        rebuilt.open(experience
                .getBean(com.ebenyra.common.application.ports.UnitOfWork.class)
                .call(
                        experience.getBean(com.ebenyra.experiencequery.application.port.ProjectionStore.class)
                                ::beginRebuild));
        assertThat(CatalogStack.ok(tickerRead(cursor, staffId))
                        .body()
                        .get("resnapshot")
                        .asBoolean())
                .isTrue();
        assertThat(CatalogStack.get(
                                experience, ExperienceView.OPERATOR, "/v1/staff/trading/ticker" + stack.scopeQuery())
                        .body()
                        .get("entries")
                        .toString())
                .contains("VIEW_REBUILT");
    }

    private static CatalogStack.Response tickerRead(String cursor, String... sessions) {
        return CatalogStack.post(
                experience,
                ExperienceView.REALTIME,
                "/internal/v1/realtime/ticker-reads",
                Map.of("tenantId", stack.tenant, "bookId", stack.book, "sessionIds", sessions, "cursor", cursor));
    }

    private boolean shown(UUID event) {
        return ExperienceView.events(experience, stack).contains(event.toString());
    }

    private Map<String, Boolean> locks(UUID event) {
        Map<String, Boolean> locks = new LinkedHashMap<>();
        ok(ExperienceView.markets(experience, stack, event))
                .body()
                .get("data")
                .forEach(market -> locks.put(
                        market.get("marketId").asString(), market.get("locked").asBoolean()));
        return locks;
    }

    @Test
    void aViewBetweenTwoCalculationsShowsNeitherAsOpenAndLateFactsChangeNothing() {
        UUID event = UUID.randomUUID();
        UUID profile = ExperienceView.MAIN;
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID home = UUID.randomUUID();
        UUID total = UUID.randomUUID();
        // An offer before its board is not shown.
        offer(event, profile, home, 1, "OPEN", first);
        assertThat(ExperienceView.markets(experience, stack, event).status()).isEqualTo(404);
        board(event, 1, "ON_BOARD", soon);
        offer(event, profile, total, 1, "OPEN", first);
        assertThat(locks(event)).containsEntry(home.toString(), false).containsEntry(total.toString(), false);

        offer(event, profile, home, 3, "OPEN", second);
        assertThat(locks(event)).containsEntry(home.toString(), true).containsEntry(total.toString(), true);
        offer(event, profile, total, 2, "SUSPENDED", first);
        assertThat(locks(event)).containsEntry(home.toString(), false).containsEntry(total.toString(), true);

        offer(event, profile, home, 2, "CLOSED", first);
        assertThat(locks(event)).containsEntry(home.toString(), false);
        board(event, 2, "ON_BOARD", soon);
        assertThat(locks(event)).containsEntry(home.toString(), true);
    }

    @Test
    void theCardOfABoardEventIsReadFromItsOwnersAndNotInventedWhileOneIsSilent() throws Exception {
        String code = "C" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        var events = new EventFixtures(stack);
        UUID event =
                new MarketFixtures(stack).game(events, events.sport(code), code).event();
        int revision = Math.toIntExact(
                CatalogStack.count("event_lifecycle", "SELECT revision FROM event WHERE id = ?", event));
        board(event, 1, "ON_BOARD", soon, revision);
        String cards = "SELECT count(*) FROM event_card WHERE event_id = ?";
        try (var silent = ExperienceView.start(
                stack, "--EBENYRA_EVENTS_URL=http://127.0.0.1:1", "--EBENYRA_CATALOG_URL=http://127.0.0.1:1")) {
            var none = silent.getBean(com.ebenyra.experiencequery.application.CardService.class)
                    .fill();
            assertThat(none.missing()).isPositive();
        }
        try (var filled = ExperienceView.start(
                stack,
                "--EBENYRA_EVENTS_URL=" + CatalogStack.url(stack.events),
                "--EBENYRA_CATALOG_URL=" + CatalogStack.url(stack.catalog))) {
            var service = filled.getBean(com.ebenyra.experiencequery.application.CardService.class);
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> {
                        service.fill();
                        return CatalogStack.count("experience_query", cards, event) == 1;
                    });
            assertThat(CatalogStack.count(
                            "experience_query",
                            "SELECT count(*) FROM event_card c JOIN catalog_name n ON n.tenant_id = c.tenant_id"
                                    + " AND n.entry_id = c.sport_id AND n.revision = c.sport_revision"
                                    + " WHERE c.event_id = ?",
                            event))
                    .isOne();
        }
    }

    @Test
    void aCardWithoutOneOfItsNamesIsNotKept() {
        var store = experience.getBean(com.ebenyra.experiencequery.application.port.CardStore.class);
        var transaction = experience.getBean(com.ebenyra.common.application.ports.UnitOfWork.class);
        var card = new com.ebenyra.experiencequery.domain.EventCard(
                UUID.randomUUID(),
                1,
                new com.ebenyra.experiencequery.domain.EventCard.Ref(UUID.randomUUID(), 1),
                null,
                null,
                null,
                java.util.List.of());
        var scope = new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book);
        // As after a clear between reading the names and keeping the card.
        assertThat(transaction.call(() -> store.keep(scope, card, java.util.Map.of())))
                .isFalse();
        assertThat(CatalogStack.count(
                        "experience_query", "SELECT count(*) FROM event_card WHERE event_id = ?", card.eventId()))
                .isZero();
    }

    @Test
    void theListNarrowsOrdersByStartAndGoesOnFromItsCursor() {
        UUID sport = UUID.randomUUID();
        Instant early = Instant.parse("2027-01-01T10:00:00Z");
        Instant late = Instant.parse("2027-01-02T10:00:00Z");
        UUID second = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID unstated = UUID.randomUUID();
        UUID nameless = UUID.randomUUID();
        for (var one : java.util.List.of(second, first, unstated)) {
            projection.boardChanged(
                    delivery("EventBoardChanged", one, 1, "ON_BOARD" + soon),
                    new BoardRow(one, 1, "ON_BOARD", "SCHEDULED", 1, soon));
        }
        card(second, 1, sport, late);
        card(first, 1, sport, early);
        card(unstated, 1, sport, null);
        // On the board at another revision than its card: not listed, and unknown in detail.
        projection.boardChanged(
                delivery("EventBoardChanged", nameless, 1, "ON_BOARD" + soon),
                new BoardRow(nameless, 1, "ON_BOARD", "SCHEDULED", 2, soon));
        card(nameless, 1, sport, early);

        String path = "/v1/events" + stack.scopeQuery() + "&sportId=" + sport;
        assertThat(ids(path)).containsExactly(first, second, unstated);
        assertThat(ids(path + "&startFrom=" + early + "&startTo=" + late)).containsExactly(first);
        assertThat(ids(path + "&view=LIVE")).isEmpty();
        assertThat(view("/v1/events/" + nameless + stack.scopeQuery()).status()).isEqualTo(404);
        assertThat(view("/v1/events/" + first + stack.scopeQuery())
                        .body()
                        .get("sport")
                        .get("name")
                        .asString())
                .isEqualTo("Sport " + sport);

        var page = view(path + "&limit=2").body();
        String cursor = page.get("nextCursor").asString();
        assertThat(ids(path + "&limit=2&cursor=" + cursor)).containsExactly(unstated);
        assertThat(view(path + "&view=UPCOMING&cursor=" + cursor).code()).isEqualTo("INVALID_CURSOR");
        assertThat(view(path + "&cursor=" + cursor + "x").code()).isEqualTo("INVALID_CURSOR");
        experience
                .getBean(com.ebenyra.common.application.ports.UnitOfWork.class)
                .run(() -> {
                    var store = experience.getBean(com.ebenyra.experiencequery.application.port.ProjectionStore.class);
                    store.activate(store.beginRebuild());
                });
        assertThat(view(path + "&cursor=" + cursor).code()).isEqualTo("CURSOR_EXPIRED");
    }

    @Test
    void navigationNamesOnlyWhatIsOfferedAndCountsLiveEventsOnce() {
        UUID sport = UUID.randomUUID();
        UUID competition = UUID.randomUUID();
        UUID season = UUID.randomUUID();
        UUID live = UUID.randomUUID();
        UUID upcoming = UUID.randomUUID();
        pinned(live, sport, competition, season, 1);
        pinned(upcoming, sport, competition, season, 2);
        projection.boardChanged(
                delivery("EventBoardChanged", live, 1, "live"),
                new BoardRow(live, 1, "ON_BOARD", "IN_PROGRESS", 1, soon));
        projection.boardChanged(
                delivery("EventBoardChanged", upcoming, 1, "upcoming"),
                new BoardRow(upcoming, 1, "ON_BOARD", "SCHEDULED", 1, soon));

        var navigation =
                view("/v1/sports/navigation" + stack.scopeQuery()).body().get("data");
        // Something live comes first; among the sports of this test class only this one has it.
        var first = navigation.get(0);
        assertThat(first.get("id").asString()).isEqualTo(sport.toString());
        assertThat(first.get("liveEventCount").asInt()).isOne();
        // The newest name that a visible event pins.
        assertThat(first.get("name").asString()).isEqualTo("Sport 2");
        assertThat(view("/v1/sports/" + sport + "/competitions" + stack.scopeQuery())
                        .body()
                        .get(0)
                        .get("id")
                        .asString())
                .isEqualTo(competition.toString());
        assertThat(view("/v1/competitions/" + competition + "/seasons" + stack.scopeQuery())
                        .body()
                        .get(0)
                        .get("liveEventCount")
                        .asInt())
                .isOne();
        assertThat(view("/v1/sports/" + UUID.randomUUID() + "/competitions" + stack.scopeQuery())
                        .status())
                .isEqualTo(404);
        assertThat(view("/v1/sports/navigation?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID())
                        .status())
                .isEqualTo(403);
        assertThat(view("/v1/events/" + live + "?tenantId=" + UUID.randomUUID() + "&bookId=" + stack.book)
                        .status())
                .isEqualTo(403);
        assertThat(view("/v1/events" + stack.scopeQuery() + "&startFrom=%2B300000-01-01T00:00:00Z")
                        .code())
                .isEqualTo("INVALID_REQUEST");
        // Events without a start are paged by identifier, none twice and none missed.
        String path = "/v1/events" + stack.scopeQuery() + "&sportId=" + sport + "&limit=1";
        var page = view(path).body();
        var seen = new java.util.ArrayList<>(ids(path));
        seen.addAll(ids(path + "&cursor=" + page.get("nextCursor").asString()));
        assertThat(seen).containsExactlyInAnyOrder(live, upcoming);

        // A start long past, as a typing mistake makes one, can still be paged past.
        UUID mistyped = UUID.randomUUID();
        card(mistyped, 1, sport, Instant.parse("1926-05-01T10:00:00Z"));
        projection.boardChanged(
                delivery("EventBoardChanged", mistyped, 1, "mistyped"),
                new BoardRow(mistyped, 1, "ON_BOARD", "SCHEDULED", 1, soon));
        var start = view(path).body();
        assertThat(start.get("data").get(0).get("eventId").asString()).isEqualTo(mistyped.toString());
        assertThat(ids(path + "&cursor=" + start.get("nextCursor").asString())).hasSize(1);
    }

    @Test
    void theLogTellsWhatChangedSinceAPositionAndNothingAboutWhatWasNeverShown() {
        var stream = experience.getBean(com.ebenyra.experiencequery.application.StreamService.class);
        var scope = new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book);
        var from = position();
        UUID shown = UUID.randomUUID();
        UUID never = UUID.randomUUID();
        board(shown, 1, "ON_BOARD", soon);
        board(never, 1, "OFF_BOARD", null);
        var onBoard = stream.since(scope, from);
        assertThat(onBoard.changes())
                .filteredOn(change -> change.eventId().equals(shown))
                .isNotEmpty()
                .allSatisfy(change -> assertThat(change.event()).isNotNull());
        board(shown, 2, "OFF_BOARD", null);

        var changes = stream.since(scope, from);
        assertThat(changes.resnapshot()).isFalse();
        assertThat(changes.changes())
                .filteredOn(change -> change.eventId().equals(shown))
                .singleElement()
                .satisfies(change -> assertThat(change.event()).isNull());
        assertThat(stream.since(scope, onBoard.next()).changes())
                .filteredOn(change -> change.eventId().equals(shown))
                .singleElement()
                .satisfies(change -> assertThat(change.event()).isNull());
        assertThat(changes.changes()).noneMatch(change -> change.eventId().equals(never));
        assertThat(stream.since(scope, changes.next()).changes())
                .noneMatch(change -> change.eventId().equals(shown));
        // A position of another epoch, or beyond the log, is not continued from.
        assertThat(stream.since(
                                scope,
                                new com.ebenyra.experiencequery.application.StreamService.Position(
                                        UUID.randomUUID(), 0))
                        .resnapshot())
                .isTrue();
        assertThat(stream.since(
                                scope,
                                new com.ebenyra.experiencequery.application.StreamService.Position(
                                        from.epoch(), Long.MAX_VALUE))
                        .resnapshot())
                .isTrue();
        stream.started();
        assertThat(stream.since(scope, changes.next()).resnapshot()).isTrue();
    }

    @Test
    void whatRunsOutOfTimeIsToldWithoutAnyFact() throws Exception {
        var stream = experience.getBean(com.ebenyra.experiencequery.application.StreamService.class);
        var scope = new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book);
        UUID event = UUID.randomUUID();
        board(event, 1, "ON_BOARD", Instant.now().plusSeconds(3));
        var from = position();
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(30))
                .until(() -> {
                    // The tests sweep by hand, so that none runs behind a test's back.
                    stream.sweep();
                    return stream.since(scope, from).changes().stream()
                            .anyMatch(change -> change.eventId().equals(event) && change.event() == null);
                });
    }

    @Test
    void aRemovalAfterTheTimeRanOutIsStillToldAndAHiddenEventNeverIs() throws Exception {
        var stream = experience.getBean(com.ebenyra.experiencequery.application.StreamService.class);
        var scope = new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book);
        UUID shown = UUID.randomUUID();
        UUID nameless = UUID.randomUUID();
        Instant soonGone = Instant.now().plusSeconds(3);
        board(shown, 1, "ON_BOARD", soonGone);
        var from = position();
        // On the board without a card: never shown, so neither its lapse nor its removal is mentioned.
        projection.boardChanged(
                delivery("EventBoardChanged", nameless, 1, "nameless"),
                new BoardRow(nameless, 1, "ON_BOARD", "SCHEDULED", 9, soonGone));
        Thread.sleep(4_000);
        board(shown, 2, "OFF_BOARD", null);
        stream.sweep();
        var changes = stream.since(scope, from).changes();
        assertThat(changes)
                .filteredOn(change -> change.eventId().equals(shown))
                .singleElement()
                .satisfies(change -> assertThat(change.event()).isNull());
        assertThat(changes).noneMatch(change -> change.eventId().equals(nameless));
    }

    /** The position that a player read hands out, as the service behind the stream reads it. */
    private com.ebenyra.experiencequery.application.StreamService.Position position() {
        var parts = new String(
                        java.util.Base64.getUrlDecoder().decode(streamCursor()),
                        java.nio.charset.StandardCharsets.UTF_8)
                .split("\\|");
        return new com.ebenyra.experiencequery.application.StreamService.Position(
                UUID.fromString(parts[1]), Long.parseLong(parts[2]));
    }

    private String streamCursor() {
        return view("/v1/events" + stack.scopeQuery())
                .body()
                .get("streamCursor")
                .asString();
    }

    @Test
    void onlyTheStreamServiceReadsChangesFromAPositionThatAReadHandedOut() {
        var opened = openSession();
        String ticket = opened.get("ticket").asString();
        var redeemed = redeem(ExperienceView.REALTIME, ticket);
        assertThat(redeemed.status()).isEqualTo(200);
        assertThat(redeemed.body().get("bookId").asString()).isEqualTo(stack.book.toString());
        String path = "/internal/v1/stream?session=" + opened.get("sessionId").asString() + "&cursor=";
        String cursor = streamCursor();
        UUID event = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);

        var changes = CatalogStack.ok(CatalogStack.get(experience, ExperienceView.REALTIME, path + cursor))
                .body();
        assertThat(changes.get("resnapshot").asBoolean()).isFalse();
        assertThat(changes.get("changes")
                        .valueStream()
                        .map(change -> change.get("eventId").asString()))
                .contains(event.toString());
        assertThat(changes.get("cursor").asString()).isNotEqualTo(cursor);
        assertThat(CatalogStack.get(experience, ExperienceView.PLAYER, path + cursor)
                        .status())
                .isEqualTo(403);
        assertThat(CatalogStack.get(experience, ExperienceView.REALTIME, path + "damaged")
                        .status())
                .isEqualTo(400);
    }

    @Test
    void aTicketIsUsedOnceAndARevokedOrUnknownSessionReadsNothing() {
        var opened = openSession();
        String ticket = opened.get("ticket").asString();
        String id = opened.get("sessionId").asString();
        String path = "/internal/v1/stream?session=" + id + "&cursor=" + streamCursor();
        // Before the ticket is used there is no session to read with.
        assertThat(CatalogStack.get(experience, ExperienceView.REALTIME, path).status())
                .isEqualTo(404);
        assertThat(redeem(ExperienceView.PLAYER, ticket).status()).isEqualTo(403);
        assertThat(redeem(ExperienceView.REALTIME, ticket).status()).isEqualTo(200);
        assertThat(redeem(ExperienceView.REALTIME, ticket).status()).isEqualTo(404);
        assertThat(redeem(ExperienceView.REALTIME, "unknown").status()).isEqualTo(404);
        assertThat(CatalogStack.get(experience, ExperienceView.REALTIME, path).status())
                .isEqualTo(200);

        String revocation = "/v1/realtime/sessions/" + id + "/revocation";
        String otherBook = "{\"tenantId\":\"" + stack.tenant + "\",\"bookId\":\"" + UUID.randomUUID() + "\"}";
        assertThat(CatalogStack.post(experience, ExperienceView.PLAYER, revocation, otherBook)
                        .status())
                .isEqualTo(403);
        assertThat(CatalogStack.post(experience, ExperienceView.PLAYER, revocation, book())
                        .status())
                .isEqualTo(204);
        assertThat(CatalogStack.get(experience, ExperienceView.REALTIME, path).status())
                .isEqualTo(404);
    }

    private static ConfigurableApplicationContext gateway(String origin) {
        return com.ebenyra.websocketgateway.WebSocketGatewayApplication.builder()
                .run(
                        // The gateway has no database; the shared test classpath would give it one.
                        "--spring.autoconfigure.exclude="
                                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration,"
                                + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
                                + "com.ebenyra.infrastructure.dataaccess.DataaccessAutoConfiguration,"
                                + "com.ebenyra.infrastructure.messaging.MessagingAutoConfiguration,"
                                + "com.ebenyra.infrastructure.outbox.InvalidationAutoConfiguration,"
                                + "com.ebenyra.infrastructure.outbox.OutboxAutoConfiguration",
                        "--server.port=0",
                        "--management.server.port=0",
                        "--ebenyra.transport.insecure-allowed=true",
                        "--EBENYRA_EXPERIENCE_URL=" + CatalogStack.url(experience),
                        "--EBENYRA_REALTIME_TOKEN=" + ExperienceView.REALTIME,
                        "--EBENYRA_ALLOWED_ORIGINS=" + origin,
                        "--EBENYRA_REALTIME_POLL_DELAY=100ms");
    }

    @Test
    void aStaffSocketIsToldWhatWasPublishedAndIsCutOffWhenRevoked() throws Exception {
        String origin = "http://allowed.example";
        try (var live = gateway(origin)) {
            var opened = CatalogStack.post(experience, ExperienceView.OPERATOR, "/v1/staff/realtime/sessions", book())
                    .body();
            String cursor = CatalogStack.ok(CatalogStack.get(
                            experience, ExperienceView.OPERATOR, "/v1/staff/trading/ticker" + stack.scopeQuery()))
                    .body()
                    .get("cursor")
                    .asString();
            var frames = new java.util.concurrent.LinkedBlockingQueue<String>();
            var closed = new java.util.concurrent.CompletableFuture<Integer>();
            var listener = new java.net.http.WebSocket.Listener() {
                private final StringBuilder part = new StringBuilder();

                @Override
                public java.util.concurrent.CompletionStage<?> onText(
                        java.net.http.WebSocket socket, CharSequence data, boolean last) {
                    part.append(data);
                    if (last) {
                        frames.add(part.toString());
                        part.setLength(0);
                    }
                    socket.request(1);
                    return null;
                }

                @Override
                public java.util.concurrent.CompletionStage<?> onClose(
                        java.net.http.WebSocket socket, int status, String reason) {
                    closed.complete(status);
                    return null;
                }
            };
            var socket = java.net.http.HttpClient.newHttpClient()
                    .newWebSocketBuilder()
                    .header("Origin", origin)
                    .subprotocols(
                            "ebenyra.realtime.v1",
                            "ticket." + opened.get("ticket").asString())
                    .buildAsync(
                            java.net.URI.create(CatalogStack.url(live).replaceFirst("^http", "ws") + "/v1/realtime"),
                            listener)
                    .get(5, java.util.concurrent.TimeUnit.SECONDS);
            UUID market = UUID.randomUUID();
            socket.sendText(
                            "{\"type\":\"SUBSCRIBE\",\"requestId\":\"t1\",\"channel\":\"trading.odds-ticker\",\"scope\":"
                                    + book() + ",\"filter\":{\"marketId\":\"" + market + "\"},\"afterCursor\":\""
                                    + cursor + "\"}",
                            true)
                    .join();
            assertThat(next(frames)).contains("SUBSCRIBED");

            publish(UUID.randomUUID(), UUID.randomUUID(), market, 1, "OPEN", UUID.randomUUID(), 1, "+100");
            assertThat(until(frames, market)).contains("\"type\":\"TICKER\"").contains("\"kind\":\"PUBLISHED\"");

            CatalogStack.post(
                    experience,
                    ExperienceView.OPERATOR,
                    "/v1/staff/realtime/sessions/" + opened.get("sessionId").asString() + "/revocation",
                    book());
            assertThat(closed.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(4401);
        }
    }

    @Test
    void aConnectedClientSeesABoardChangeAndItsRemovalAndIsCutOffWhenRevoked() throws Exception {
        String origin = "http://allowed.example";
        try (var live = gateway(origin)) {
            var opened = openSession();
            var frames = new java.util.concurrent.LinkedBlockingQueue<String>();
            var closed = new java.util.concurrent.CompletableFuture<Integer>();
            var listener = new java.net.http.WebSocket.Listener() {
                private final StringBuilder part = new StringBuilder();

                @Override
                public java.util.concurrent.CompletionStage<?> onText(
                        java.net.http.WebSocket socket, CharSequence data, boolean last) {
                    part.append(data);
                    if (last) {
                        frames.add(part.toString());
                        part.setLength(0);
                    }
                    socket.request(1);
                    return null;
                }

                @Override
                public java.util.concurrent.CompletionStage<?> onClose(
                        java.net.http.WebSocket socket, int status, String reason) {
                    closed.complete(status);
                    return null;
                }
            };
            String cursor = streamCursor();
            var socket = java.net.http.HttpClient.newHttpClient()
                    .newWebSocketBuilder()
                    .header("Origin", origin)
                    .subprotocols(
                            "ebenyra.realtime.v1",
                            "ticket." + opened.get("ticket").asString())
                    .buildAsync(
                            java.net.URI.create(CatalogStack.url(live).replaceFirst("^http", "ws") + "/v1/realtime"),
                            listener)
                    .get(5, java.util.concurrent.TimeUnit.SECONDS);
            socket.sendText(
                            "{\"type\":\"SUBSCRIBE\",\"requestId\":\"r1\",\"channel\":\"events.board\",\"scope\":"
                                    + book() + ",\"filter\":{\"view\":\"ALL\",\"sportId\":\""
                                    + UUID.nameUUIDFromBytes("sport".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                                    + "\"},\"afterCursor\":\"" + cursor + "\"}",
                            true)
                    .join();
            assertThat(next(frames)).contains("SUBSCRIBED");

            UUID event = UUID.randomUUID();
            board(event, 1, "ON_BOARD", soon);
            assertThat(until(frames, event)).contains("\"sportingStatus\":\"SCHEDULED\"");

            // Of another sport: told as not in the view.
            UUID other = UUID.randomUUID();
            card(other, 1, UUID.randomUUID(), null);
            projection.boardChanged(
                    delivery("EventBoardChanged", other, 1, "ON_BOARD"),
                    new BoardRow(other, 1, "ON_BOARD", "SCHEDULED", 1, soon));
            assertThat(until(frames, other)).contains("\"eventId\":\"" + other + "\",\"event\":null");

            board(event, 2, "OFF_BOARD", null);
            assertThat(until(frames, event)).contains("\"event\":null");

            assertThat(CatalogStack.post(
                                    experience,
                                    ExperienceView.PLAYER,
                                    "/v1/realtime/sessions/"
                                            + opened.get("sessionId").asString() + "/revocation",
                                    book())
                            .status())
                    .isEqualTo(204);
            assertThat(closed.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(4401);
        }
    }

    @Test
    void aClientThatComesBackAfterTheGatewayRestartsGetsWhatItMissedFromWhereItStood() throws Exception {
        String origin = "http://allowed.example";
        UUID event = UUID.randomUUID();
        String stood;
        try (var live = gateway(origin)) {
            var client = connect(live, origin, openSession(), streamCursor());
            assertThat(next(client.frames())).contains("SUBSCRIBED");
            board(event, 1, "ON_BOARD", soon);
            var frame = CatalogStack.JSON.readTree(until(client.frames(), event));
            stood = frame.get("cursor").asString();
            client.socket().abort();
        }
        // Taken off while nobody was connected.
        board(event, 2, "OFF_BOARD", null);
        try (var live = gateway(origin)) {
            var client = connect(live, origin, openSession(), stood);
            assertThat(next(client.frames())).contains("SUBSCRIBED");
            var frame = CatalogStack.JSON.readTree(until(client.frames(), event));
            assertThat(frame.get("previousCursor").asString()).isEqualTo(stood);
            assertThat(frame.toString()).contains("\"event\":null").doesNotContain("RESNAPSHOT");
            client.socket().abort();
        }
    }

    @Test
    void aWatcherOfAnEventIsToldItsPricesAsTheyChange() throws Exception {
        String origin = "http://allowed.example";
        UUID event = UUID.randomUUID();
        UUID market = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        try (var live = gateway(origin)) {
            var client = connect(
                    live, origin, openSession(), streamCursor(), "event.markets", "{\"eventId\":\"" + event + "\"}");
            assertThat(next(client.frames())).contains("SUBSCRIBED");

            offer(event, ExperienceView.MAIN, market, 1, "OPEN", UUID.randomUUID());

            var delta = CatalogStack.JSON.readTree(until(client.frames(), event));
            var markets = delta.get("changes").get(0).get("markets");
            var read = view("/v1/events/" + event + "/markets" + stack.scopeQuery())
                    .body();
            assertThat(markets.get("data").get(0).get("marketId").asString()).isEqualTo(market.toString());
            assertThat(markets.get("data")).isEqualTo(read.get("data"));
            assertThat(markets.get("data").get(0).get("selections").get(0).has("american"))
                    .isTrue();
            client.socket().abort();
        }
    }

    private record Connected(java.net.http.WebSocket socket, java.util.concurrent.BlockingQueue<String> frames) {}

    /** A player of the book, subscribed to its whole board from the position. */
    private Connected connect(
            ConfigurableApplicationContext live, String origin, tools.jackson.databind.JsonNode session, String cursor)
            throws Exception {
        return connect(live, origin, session, cursor, "events.board", "{\"view\":\"ALL\"}");
    }

    private Connected connect(
            ConfigurableApplicationContext live,
            String origin,
            tools.jackson.databind.JsonNode session,
            String cursor,
            String channel,
            String filter)
            throws Exception {
        var frames = new java.util.concurrent.LinkedBlockingQueue<String>();
        var listener = new java.net.http.WebSocket.Listener() {
            private final StringBuilder part = new StringBuilder();

            @Override
            public java.util.concurrent.CompletionStage<?> onText(
                    java.net.http.WebSocket socket, CharSequence data, boolean last) {
                part.append(data);
                if (last) {
                    frames.add(part.toString());
                    part.setLength(0);
                }
                socket.request(1);
                return null;
            }
        };
        var socket = java.net.http.HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .header("Origin", origin)
                .subprotocols(
                        "ebenyra.realtime.v1", "ticket." + session.get("ticket").asString())
                .buildAsync(
                        java.net.URI.create(CatalogStack.url(live).replaceFirst("^http", "ws") + "/v1/realtime"),
                        listener)
                .get(5, java.util.concurrent.TimeUnit.SECONDS);
        socket.sendText(
                        "{\"type\":\"SUBSCRIBE\",\"requestId\":\"r1\",\"channel\":\"" + channel + "\",\"scope\":"
                                + book() + ",\"filter\":" + filter + ",\"afterCursor\":\"" + cursor + "\"}",
                        true)
                .join();
        return new Connected(socket, frames);
    }

    private static String next(java.util.concurrent.BlockingQueue<String> frames) throws InterruptedException {
        String frame = frames.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(frame).as("a frame within five seconds").isNotNull();
        return frame;
    }

    /** The next frame that is about the event; the view holds what other tests put there. */
    private static String until(java.util.concurrent.BlockingQueue<String> frames, UUID event)
            throws InterruptedException {
        String frame = next(frames);
        while (!frame.contains(event.toString())) {
            frame = next(frames);
        }
        return frame;
    }

    private String book() {
        return "{\"tenantId\":\"" + stack.tenant + "\",\"bookId\":\"" + stack.book + "\"}";
    }

    private tools.jackson.databind.JsonNode openSession() {
        var response = CatalogStack.post(experience, ExperienceView.PLAYER, "/v1/realtime/sessions", book());
        assertThat(response.status()).isEqualTo(201);
        return response.body();
    }

    private CatalogStack.Response redeem(String token, String ticket) {
        return CatalogStack.post(
                experience, token, "/internal/v1/realtime/redemptions", "{\"ticket\":\"" + ticket + "\"}");
    }

    private void pinned(UUID event, UUID sport, UUID competition, UUID season, int revision) {
        var store = experience.getBean(com.ebenyra.experiencequery.application.port.CardStore.class);
        var sportRef = new EventCard.Ref(sport, revision);
        var competitionRef = new EventCard.Ref(competition, 1);
        var seasonRef = new EventCard.Ref(season, 1);
        var card = new EventCard(event, 1, sportRef, competitionRef, seasonRef, null, java.util.List.of());
        var names = java.util.Map.of(
                new EventCard.Named(EventCard.Kind.SPORT, sportRef), "Sport " + revision,
                new EventCard.Named(EventCard.Kind.COMPETITION, competitionRef), "Competition",
                new EventCard.Named(EventCard.Kind.SEASON, seasonRef), "Season");
        experience
                .getBean(com.ebenyra.common.application.ports.UnitOfWork.class)
                .run(() -> store.keep(
                        new com.ebenyra.common.domain.valueobjects.Scope(stack.tenant, stack.book), card, names));
    }

    private CatalogStack.Response view(String path) {
        return CatalogStack.get(experience, ExperienceView.PLAYER, path);
    }

    private java.util.List<UUID> ids(String path) {
        return view(path)
                .body()
                .get("data")
                .valueStream()
                .map(card -> UUID.fromString(card.get("eventId").asString()))
                .toList();
    }

    @Test
    void aPlayerSeesOnlyTheBooksMainProfile() {
        UUID event = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        UUID main = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        offer(event, ExperienceView.MAIN, main, 1, "OPEN", generation);
        offer(event, UUID.randomUUID(), other, 1, "OPEN", generation);
        assertThat(locks(event)).containsOnlyKeys(main.toString());

        UUID second = UUID.randomUUID();
        offer(event, ExperienceView.MAIN, second, 1, "OPEN", generation);
        String path = "/v1/events/" + event + "/markets" + stack.scopeQuery() + "&limit=1";
        var first = view(path).body();
        var rest = view(path + "&cursor=" + first.get("nextCursor").asString()).body();
        assertThat(java.util.List.of(
                        first.get("data").get(0).get("marketId").asString(),
                        rest.get("data").get(0).get("marketId").asString()))
                .containsExactlyInAnyOrder(main.toString(), second.toString());
        assertThat(rest.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void marketsAreGroupedBySportAndTemplateWhateverTheMainLineAndTheRestAreOther() {
        UUID event = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        UUID full = UUID.randomUUID();
        UUID half = UUID.randomUUID();
        UUID derived = UUID.randomUUID();
        UUID unnamed = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        typed(
                event,
                full,
                generation,
                null,
                new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 1, "REGULATION"));
        typed(
                event,
                half,
                generation,
                null,
                new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 1, "HALF_1"));
        typed(
                event,
                derived,
                generation,
                full,
                new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 1, "REGULATION"));
        UUID quarter = UUID.randomUUID();
        typed(
                event,
                quarter,
                generation,
                null,
                new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 1, "QUARTER_1"));
        // A new revision of a template is OTHER until it is named.
        typed(
                event,
                unnamed,
                generation,
                null,
                new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 2, "REGULATION"));

        String path = "/v1/events/" + event + "/markets" + stack.scopeQuery();
        assertThat(view(path).body().get("data")).hasSize(5);
        for (var expected : java.util.Map.of("GAME_PROPS", half, "PLAYER_PROPS", quarter, "OTHER", unnamed)
                .entrySet()) {
            var data = view(path + "&group=" + expected.getKey()).body().get("data");
            assertThat(data).hasSize(1);
            assertThat(data.get(0).get("marketId").asString())
                    .isEqualTo(expected.getValue().toString());
            assertThat(data.get(0).get("group").asString()).isEqualTo(expected.getKey());
        }
        // Derived lines are a role, not a classification; the earlier filter still lists them.
        var lines = view(path + "&group=DERIVATIVES").body().get("data");
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).get("marketId").asString()).isEqualTo(derived.toString());
        assertThat(lines.get(0).get("group").asString()).isEqualTo("MAIN");
        assertThat(lines.get(0).get("lineRole").asString()).isEqualTo("DERIVED");
        // The line of a family names its main market; a market of no family names none.
        assertThat(view(path).body().get("data")).allSatisfy(market -> {
            boolean ofFamily = derived.toString().equals(market.get("marketId").asString());
            assertThat(market.path("mainMarketId").isString()).isEqualTo(ofFamily);
            if (ofFamily) {
                assertThat(market.get("mainMarketId").asString()).isEqualTo(full.toString());
            }
        });
        // A line derived from a main line keeps the group of its template.
        assertThat(view(path + "&group=MAIN").body().get("data"))
                .extracting(market -> market.get("marketId").asString())
                .containsExactlyInAnyOrder(full.toString(), derived.toString());

        // A cursor belongs to the group that gave it.
        typed(
                event,
                UUID.randomUUID(),
                generation,
                null,
                new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 1, "REGULATION"));
        String cursor =
                view(path + "&group=MAIN&limit=1").body().get("nextCursor").asString();
        assertThat(view(path + "&group=MAIN&limit=1&cursor=" + cursor).body().get("data"))
                .hasSize(1);
        assertThat(view(path + "&limit=1&cursor=" + cursor).status()).isEqualTo(400);
        assertThat(view(path + "&group=UNKNOWN").status()).isEqualTo(400);
    }

    private void typed(UUID event, UUID market, UUID generation, UUID mainMarket, MarketType type) {
        projection.offered(
                delivery("MarketOpened", market, 1, "typed" + generation),
                new OfferRow(
                        event,
                        ExperienceView.MAIN,
                        market,
                        1,
                        "OPEN",
                        1,
                        generation,
                        1,
                        1,
                        soon,
                        java.util.List.of(new OfferRow.Selection("OUTCOME:OVER", "-110", "1.9090")),
                        null,
                        mainMarket,
                        type,
                        null),
                null);
    }

    @Test
    void authorityCountsOnlyForItsBoardRevisionAndAContradictionHidesForGood() {
        UUID event = UUID.randomUUID();
        UUID renewal = UUID.randomUUID();
        projection.authorityRenewed(delivery("EventBoardAuthorityRenewed", renewal, 1, "early"), event, 3, soon);
        board(event, 2, "ON_BOARD", past);
        assertThat(shown(event)).isFalse();
        board(event, 3, "ON_BOARD", past);
        assertThat(shown(event)).isTrue();
        // A revision that arrives after a later one changes nothing.
        board(event, 1, "OFF_BOARD", null);
        assertThat(shown(event)).isTrue();
        board(event, 4, "ON_BOARD", null);
        assertThat(shown(event)).isFalse();

        UUID contradicted = UUID.randomUUID();
        board(contradicted, 1, "ON_BOARD", soon);
        assertThat(shown(contradicted)).isTrue();
        board(contradicted, 1, "OFF_BOARD", null);
        assertThat(shown(contradicted)).isFalse();
        board(contradicted, 2, "ON_BOARD", soon);
        assertThat(shown(contradicted)).isFalse();
    }

    private static final MarketType MAIN_TYPE =
            new MarketType(ExperienceView.GROUPED_SPORT, ExperienceView.GROUPED, 1, "REGULATION");

    private void stated(
            UUID event,
            UUID market,
            long revision,
            UUID generation,
            String state,
            String line,
            UUID mainMarket,
            String cause,
            Instant until) {
        projection.offered(
                delivery("MarketOpened", market, revision, "stated" + state + generation + line + cause),
                new OfferRow(
                        event,
                        ExperienceView.MAIN,
                        market,
                        revision,
                        state,
                        1,
                        generation,
                        revision,
                        1,
                        until,
                        List.of(new OfferRow.Selection("OUTCOME:OVER", "-110", "1.9090")),
                        line,
                        mainMarket,
                        MAIN_TYPE,
                        cause),
                null);
    }

    /** What the publication owner states about the main line of a family. */
    private void assigned(UUID event, UUID profile, String family, long revision, UUID main, UUID... members) {
        UUID aggregate =
                UUID.nameUUIDFromBytes((event + family + profile).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        projection.assigned(
                delivery("MainLineAssigned", aggregate, revision, "assigned" + main + revision),
                new com.ebenyra.experiencequery.domain.MainLine(
                        event, profile, family, main, revision, List.of(members), revision));
    }

    private Map<String, String> roles(UUID event) {
        Map<String, String> roles = new HashMap<>();
        ExperienceView.markets(experience, stack, event)
                .body()
                .get("data")
                .forEach(market -> roles.put(
                        market.get("marketId").asString(),
                        market.get("lineRole").asString()));
        return roles;
    }

    @Test
    void onlyTheAssignmentOfItsFamilyAndProfileMakesALinePrimary() {
        UUID event = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        UUID total = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        stated(event, one, 1, generation, "OPEN", "2.5", null, null, soon);
        stated(event, two, 1, generation, "OPEN", "3", null, null, soon);
        stated(event, total, 1, generation, "OPEN", "9", null, null, soon);
        assertThat(roles(event).values()).containsOnly("NOT_APPLICABLE");

        // Another profile's assignment and another family's say nothing about these two.
        assigned(event, UUID.randomUUID(), "family", 1, one, one, two);
        assigned(event, ExperienceView.MAIN, "another", 1, total, total);
        assertThat(roles(event))
                .containsEntry(one.toString(), "NOT_APPLICABLE")
                .containsEntry(two.toString(), "NOT_APPLICABLE")
                .containsEntry(total.toString(), "PRIMARY");

        assigned(event, ExperienceView.MAIN, "family", 1, one, one, two);
        assigned(event, ExperienceView.MAIN, "family", 2, two, one, two);
        // An earlier statement that arrives late changes nothing.
        assigned(event, ExperienceView.MAIN, "family", 1, one, one, two);
        assertThat(roles(event))
                .containsEntry(one.toString(), "DERIVED")
                .containsEntry(two.toString(), "PRIMARY")
                .containsEntry(total.toString(), "PRIMARY");
        var moved =
                byMarket(ExperienceView.markets(experience, stack, event).body().get("data"));
        assertThat(moved.get(one.toString()).get("mainMarketId").asString()).isEqualTo(two.toString());
        assertThat(moved.get(two.toString()).get("mainMarketId").isNull()).isTrue();
        assertThat(byMarket(card(event).get("mainMarkets"))).containsOnlyKeys(two.toString(), total.toString());

        // Another book is told nothing of this one.
        assertThat(view("/v1/markets/" + two + "/prices?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID())
                        .status())
                .isEqualTo(403);
    }

    private JsonNode card(UUID event) {
        return view("/v1/events/" + event + stack.scopeQuery()).body();
    }

    private static Map<String, JsonNode> byMarket(JsonNode markets) {
        Map<String, JsonNode> found = new HashMap<>();
        markets.forEach(market -> found.put(market.get("marketId").asString(), market));
        return found;
    }

    private static void published(JsonNode value, String definition) throws java.io.IOException {
        var required = CatalogStack.JSON
                .readTree(java.nio.file.Path.of(
                        "../../specs/011-odds-pricing-realtime/contracts/realtime.v1.schema.json"))
                .get("$defs")
                .get(definition)
                .get("required")
                .valueStream()
                .map(JsonNode::asString)
                .toList();
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(required);
    }

    @Test
    void aCardCarriesTheMainMarketsWithTheirLineRoleAndNoDerivedOrWithdrawnLine() throws Exception {
        UUID event = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        UUID main = UUID.randomUUID();
        UUID derived = UUID.randomUUID();
        UUID moneyline = UUID.randomUUID();
        UUID left = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        stated(event, main, 1, generation, "OPEN", "2.5", null, null, soon);
        stated(event, derived, 1, generation, "OPEN", "3", main, null, soon);
        stated(event, moneyline, 1, generation, "OPEN", null, null, null, soon);
        stated(event, left, 1, generation, "SUSPENDED", "2", null, "SUPERSEDED_GENERATION", soon);
        assigned(event, ExperienceView.MAIN, "total", 1, main, main, derived, left);

        var card = card(event);
        published(card, "EventCard");
        var summaries = byMarket(card.get("mainMarkets"));
        assertThat(summaries).containsOnlyKeys(main.toString(), moneyline.toString());
        published(summaries.get(main.toString()), "Market");
        assertThat(summaries.get(main.toString()).get("lineRole").asString()).isEqualTo("PRIMARY");
        assertThat(summaries.get(main.toString()).get("line").asString()).isEqualTo("2.5");
        assertThat(summaries.get(moneyline.toString()).get("lineRole").asString())
                .isEqualTo("NOT_APPLICABLE");
        assertThat(card.get("moreMainMarkets").asBoolean()).isFalse();
        assertThat(view("/v1/events" + stack.scopeQuery() + "&limit=50").body().get("data"))
                .filteredOn(
                        listed -> event.toString().equals(listed.get("eventId").asString()))
                .containsExactly(card);

        // The same offer on the card, among the markets of the event and read alone.
        var markets =
                byMarket(ExperienceView.markets(experience, stack, event).body().get("data"));
        assertThat(markets).hasSize(4);
        assertThat(markets.get(main.toString())).isEqualTo(summaries.get(main.toString()));
        assertThat(markets.get(derived.toString()).get("lineRole").asString()).isEqualTo("DERIVED");
        assertThat(markets.get(left.toString()).get("lineRole").asString()).isEqualTo("NOT_APPLICABLE");
        assertThat(markets.get(left.toString()).get("freshness").asString()).isEqualTo("STALE");
        assertThat(markets.get(left.toString()).get("locked").asBoolean()).isTrue();
        for (UUID market : List.of(main, derived, moneyline, left)) {
            var alone = view("/v1/markets/" + market + "/prices" + stack.scopeQuery())
                    .body();
            assertThat(alone.get("eventId").asString()).isEqualTo(event.toString());
            assertThat(alone.get("data")).isEqualTo(markets.get(market.toString()));
            assertThat(alone.get("freshness")).isEqualTo(alone.get("data").get("freshness"));
        }

        // What is not on offer is not vouched for as current, whoever holds it.
        stated(event, moneyline, 2, generation, "SUSPENDED", null, null, "TRADER_SUSPENDED", soon);
        var held = view("/v1/markets/" + moneyline + "/prices" + stack.scopeQuery())
                .body()
                .get("data");
        assertThat(held.get("freshness").asString()).isEqualTo("STALE");
        assertThat(held.get("availability").asString()).isEqualTo("SUSPENDED");

        // An expired price is neither current nor on offer, wherever it is read.
        stated(event, main, 2, generation, "OPEN", "2.5", null, null, past);
        var expired = byMarket(card(event).get("mainMarkets")).get(main.toString());
        assertThat(expired.get("freshness").asString()).isEqualTo("STALE");
        assertThat(expired.get("availability").asString()).isEqualTo("SUSPENDED");
        assertThat(expired.get("locked").asBoolean()).isTrue();

        // A card is bounded and says that there is more.
        for (int i = 0; i < 8; i++) {
            stated(event, UUID.randomUUID(), 1, generation, "OPEN", null, null, null, soon);
        }
        assertThat(card(event).get("mainMarkets")).hasSize(8);
        assertThat(card(event).get("moreMainMarkets").asBoolean()).isTrue();

        // A market of many selections is left off the card, which says that there is more.
        UUID crowded = UUID.randomUUID();
        UUID busy = UUID.randomUUID();
        board(crowded, 1, "ON_BOARD", soon);
        projection.offered(
                delivery("MarketOpened", busy, 1, "crowded"),
                new OfferRow(
                        crowded,
                        ExperienceView.MAIN,
                        busy,
                        1,
                        "OPEN",
                        1,
                        generation,
                        1,
                        1,
                        soon,
                        java.util.stream.IntStream.range(0, 33)
                                .mapToObj(i -> new OfferRow.Selection("OUTCOME:" + i, "+100", "2.00"))
                                .toList(),
                        null,
                        null,
                        MAIN_TYPE,
                        null),
                null);
        assertThat(card(crowded).get("mainMarkets")).isEmpty();
        assertThat(card(crowded).get("moreMainMarkets").asBoolean()).isTrue();

        // Off the board the market is answered like an unknown one.
        board(event, 2, "OFF_BOARD", null);
        assertThat(view("/v1/markets/" + main + "/prices" + stack.scopeQuery()).status())
                .isEqualTo(404);
        assertThat(view("/v1/markets/" + UUID.randomUUID() + "/prices" + stack.scopeQuery())
                        .status())
                .isEqualTo(404);
        assertThat(view("/v1/markets/" + main + "/prices?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID())
                        .status())
                .isEqualTo(403);
        assertThat(view("/v1/markets/not-a-market/prices" + stack.scopeQuery()).status())
                .isEqualTo(400);
    }

    @Test
    void lateAndRepeatedFactsNeverTakeAConnectedClientBackAndAReplayEndsInTheSameState() throws Exception {
        UUID event = UUID.randomUUID();
        UUID market = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        stated(event, market, 1, generation, "OPEN", "2.5", null, null, soon);
        String from = streamCursor();
        String watch = "{\"eventId\":\"" + event + "\"}";
        try (var live = LiveClient.gateway(CatalogStack.url(experience));
                var client = new LiveClient(live, experience, stack, "event.markets", watch, from)) {
            client.next("SUBSCRIBED");
            String cursor = from;
            stated(event, market, 3, generation, "OPEN", "2.5", null, null, soon);
            var first = client.next("DELTA");
            assertThat(first.get("previousCursor").asString()).isEqualTo(cursor);
            cursor = first.get("cursor").asString();
            assertThat(version(first)).isEqualTo(3);

            // An older fact after a newer one and the newer one again: neither is a change.
            String stood = streamCursor();
            stated(event, market, 2, generation, "OPEN", "2.5", null, null, soon);
            stated(event, market, 3, generation, "OPEN", "2.5", null, null, soon);
            assertThat(streamCursor()).isEqualTo(stood);
            assertThat(ExperienceView.markets(experience, stack, event)
                            .body()
                            .get("data")
                            .get(0)
                            .get("publicationVersion")
                            .asLong())
                    .isEqualTo(3);
            stated(event, market, 4, generation, "OPEN", "2.5", null, null, soon);
            var second = client.next("DELTA");
            // Each frame applies on the one before, so a client sees a lost, repeated or reordered one.
            assertThat(second.get("previousCursor").asString()).isEqualTo(cursor);
            assertThat(version(second)).isEqualTo(4);

            // A client that goes back to an older position is told the same state again, not the states between.
            try (var again = new LiveClient(live, experience, stack, "event.markets", watch, from)) {
                again.next("SUBSCRIBED");
                var replayed = again.next("DELTA");
                assertThat(replayed.get("previousCursor").asString()).isEqualTo(from);
                assertThat(replayed.get("cursor")).isEqualTo(second.get("cursor"));
                assertThat(version(replayed)).isEqualTo(4);
            }
        }
    }

    @Test
    void aLineThatWasAlreadyDownWhenANewerCalculationLeftItOutIsNoLongerThePrimaryLine() {
        UUID event = UUID.randomUUID();
        UUID earlier = UUID.randomUUID();
        UUID later = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        List<UUID> left = new java.util.ArrayList<>();
        for (String cause : List.of("EXPIRED", "BOARD_CHANGED", "TRADER_SUSPENDED", "TRADING_SUSPENDED")) {
            UUID line = UUID.randomUUID();
            left.add(line);
            stated(event, line, 1, earlier, "SUSPENDED", "2.5", null, cause, soon);
        }
        // Nothing is open yet, so there is nothing to tell the old calculation from: they keep their role.
        assertThat(card(event).get("mainMarkets")).hasSize(4);

        stated(event, next, 1, later, "OPEN", "3.5", null, null, soon);

        assertThat(byMarket(card(event).get("mainMarkets"))).containsOnlyKeys(next.toString());
        var markets =
                byMarket(ExperienceView.markets(experience, stack, event).body().get("data"));
        for (UUID line : left) {
            assertThat(markets.get(line.toString()).get("lineRole").asString()).isEqualTo("NOT_APPLICABLE");
            assertThat(view("/v1/markets/" + line + "/prices" + stack.scopeQuery())
                            .body()
                            .get("data"))
                    .isEqualTo(markets.get(line.toString()));
        }
    }

    private static long version(JsonNode delta) {
        return delta.get("changes")
                .get(0)
                .get("markets")
                .get("data")
                .get(0)
                .get("publicationVersion")
                .asLong();
    }

    @Test
    void aClientConnectedWhileTheViewRestartsIsLockedAndToldToReadAgain() throws Exception {
        UUID event = UUID.randomUUID();
        board(event, 1, "ON_BOARD", soon);
        int port;
        try (var socket = new java.net.ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        var first = restartable(port);
        try (var live = LiveClient.gateway("http://localhost:" + port);
                var client = new LiveClient(live, first, stack, "events.board", "{\"view\":\"ALL\"}", streamCursor())) {
            client.next("SUBSCRIBED");
            first.close();
            client.next("STALE");
            try (var second = restartable(port)) {
                assertThat(second.isRunning()).isTrue();
                var told = client.next("RESNAPSHOT_REQUIRED");
                assertThat(told.get("subscriptionId").asString()).isNotEmpty();
            }
        } finally {
            first.close();
        }
    }

    private static ConfigurableApplicationContext restartable(int port) {
        return ExperienceView.start(stack, "--server.port=" + port);
    }
}
