package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.ok;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.experiencequery.application.ProjectionService;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Delivery;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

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
                        List.of(new OfferRow.Selection("HOME", "+100", "2.00"))));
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
}
