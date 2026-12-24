package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.EVENT_READER;
import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.count;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.EventFixtures.EVENTS_API;
import static com.ebenyra.catalog.EventFixtures.facts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.identity.DerivedId;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** S07 over HTTP against PostgreSQL, reading the real catalog over HTTP. */
class EventLifecycleIT {

    private static final Instant KICKOFF = Instant.parse("2026-09-01T18:00:00Z");
    private static final List<String> STATUSES =
            List.of("DRAFT", "SCHEDULED", "POSTPONED", "IN_PROGRESS", "SUSPENDED", "ENDED", "CANCELLED", "ABANDONED");

    private static CatalogStack stack;
    private static EventFixtures events;
    private static EventFixtures.League league;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        events = new EventFixtures(stack);
        league = events.league(events.sport("SOCCER"), "PREMIER");
    }

    @AfterAll
    static void stop() {
        stack.close();
    }

    private static UUID fixture() {
        return events.create(league, CatalogStack.key(), KICKOFF);
    }

    private static List<String> moves(String from) {
        return switch (from) {
            case "DRAFT" -> List.of("SCHEDULED", "CANCELLED");
            case "SCHEDULED" -> List.of("IN_PROGRESS", "POSTPONED", "CANCELLED");
            case "POSTPONED" -> List.of("SCHEDULED", "CANCELLED");
            case "IN_PROGRESS" -> List.of("SUSPENDED", "ENDED", "ABANDONED");
            case "SUSPENDED" -> List.of("IN_PROGRESS", "ENDED", "ABANDONED");
            default -> List.of();
        };
    }

    private static List<String> pathTo(String status) {
        return switch (status) {
            case "DRAFT" -> List.of();
            case "SCHEDULED" -> List.of("SCHEDULED");
            case "POSTPONED" -> List.of("SCHEDULED", "POSTPONED");
            case "IN_PROGRESS" -> List.of("SCHEDULED", "IN_PROGRESS");
            case "SUSPENDED" -> List.of("SCHEDULED", "IN_PROGRESS", "SUSPENDED");
            case "ENDED" -> List.of("SCHEDULED", "IN_PROGRESS", "ENDED");
            case "ABANDONED" -> List.of("SCHEDULED", "IN_PROGRESS", "ABANDONED");
            default -> List.of("CANCELLED");
        };
    }

    @Test
    void onlyTheSupportedTransitionsAreAcceptedAndARefusalWritesNothing() {
        for (String from : STATUSES) {
            UUID id = fixture();
            events.move(id, pathTo(from).toArray(String[]::new));
            int revision = events.revision(id);
            long written = facts(id);
            for (String to : STATUSES) {
                if (!moves(from).contains(to)) {
                    var refused = events.status(id, revision, to);
                    assertThat(refused.code()).as(from + " -> " + to).isEqualTo("INVALID_TRANSITION");
                }
            }
            assertThat(events.revision(id)).isEqualTo(revision);
            assertThat(facts(id)).isEqualTo(written);
        }
        for (String from : STATUSES) {
            for (String to : moves(from)) {
                UUID id = fixture();
                events.move(id, pathTo(from).toArray(String[]::new));
                var body = stack.command("expectedRevision", events.revision(id), "status", to);
                if (from.equals("POSTPONED") && to.equals("SCHEDULED")) {
                    body.put("scheduledStart", KICKOFF.toString());
                }
                long written = facts(id);
                var moved = ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + id + "/status", body));
                assertThat(moved.body().get("status").asString()).isEqualTo(to);
                assertThat(facts(id)).as(from + " -> " + to).isEqualTo(written + 1);
            }
        }
    }

    @Test
    void aRescheduleKeepsIdentityAndHistoryAndStatesItsFacts() {
        UUID id = fixture();
        events.move(id, "SCHEDULED", "POSTPONED");
        assertThat(events.status(id, 3, "SCHEDULED").code()).isEqualTo("INVALID_SCHEDULE");
        var body = stack.command(
                "expectedRevision",
                3,
                "status",
                "SCHEDULED",
                "scheduledStart",
                KICKOFF.plusSeconds(86_400).toString());
        ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + id + "/status", body));
        ok(events.reschedule(id, 4, KICKOFF.plusSeconds(172_800)));

        assertThat(facts(id, "EventCreated")).isOne();
        assertThat(facts(id, "EventScheduled")).isEqualTo(2);
        assertThat(facts(id, "EventPostponed")).isOne();
        assertThat(facts(id, "EventRescheduled")).isEqualTo(2);
        var history = ok(get(stack.events, OPERATIONS, EVENTS_API + "/" + id + "/history" + stack.scopeQuery()))
                .body()
                .get("entries");
        assertThat(history.size()).isEqualTo(5);
        assertThat(history.get(3).get("previousScheduledStart").asString()).isEqualTo(KICKOFF.toString());
        assertThat(ok(events.read(id, "&revision=1"))
                        .body()
                        .get("scheduledStart")
                        .asString())
                .isEqualTo(KICKOFF.toString());

        events.move(id, "IN_PROGRESS");
        assertThat(events.reschedule(id, 6, KICKOFF).code()).isEqualTo("NOT_RESCHEDULABLE");
    }

    @Test
    void referencesMustBeUsableAndARefusalKeepsNothing() {
        var sports = new SportFixtures(stack);
        EventFixtures.League other = events.league(events.sport("RUGBY"), "UNION");
        UUID retired = sports.individual(league.sport(), "RETIRED");
        UUID team = sports.team(league.sport(), "SHORT-LIVED", retired);
        UUID competition = sports.active("competitions", league.sport(), "CUP", Map.of());
        UUID season = sports.active("seasons", competition, "2026", Map.of("participantIds", List.of(team)));
        var withRetired = new EventFixtures.League(league.sport(), competition, season, team, retired, team);
        ok(post(
                stack.catalog,
                OPERATIONS,
                SportFixtures.CATALOG + "participants/" + retired + "/archive",
                stack.command("expectedRevision", 1)));
        long before = count("event_lifecycle", "SELECT count(*) FROM event WHERE tenant_id = ?", stack.tenant);

        List<Map<String, Object>> refused = new ArrayList<>();
        // A side that is not of the season, a competition of another sport, an archived player, an unknown revision.
        refused.add(events.createBody(
                new EventFixtures.League(
                        league.sport(),
                        league.competition(),
                        league.season(),
                        other.home(),
                        other.homePlayer(),
                        league.away()),
                "bad-side",
                KICKOFF));
        refused.add(events.createBody(
                new EventFixtures.League(
                        league.sport(),
                        other.competition(),
                        other.season(),
                        league.home(),
                        league.homePlayer(),
                        league.away()),
                "bad-competition",
                KICKOFF));
        var archived = events.createBody(withRetired, "bad-player", KICKOFF);
        archived.put(
                "participants",
                List.of(Map.of(
                        "id", team, "revision", 1, "role", "HOME", "roster", List.of(EventFixtures.ref(retired)))));
        refused.add(archived);
        var unknown = events.createBody(league, "bad-revision", KICKOFF);
        unknown.put("season", Map.of("id", league.season(), "revision", 9));
        refused.add(unknown);

        // A revision that exists and was superseded is not usable either.
        EventFixtures.League moved = events.league(league.sport(), "MOVED");
        String revisions = SportFixtures.CATALOG + "competitions/" + moved.competition() + "/revisions";
        ok(post(
                stack.catalog,
                OPERATIONS,
                revisions,
                stack.command("expectedRevision", 1, "name", "renamed", "definition", Map.of())));
        ok(post(stack.catalog, OPERATIONS, revisions + "/2/activation", stack.command()));
        refused.add(events.createBody(moved, "superseded", KICKOFF));

        for (var body : refused) {
            var reply = post(stack.events, OPERATIONS, EVENTS_API, body);
            assertThat(reply.code()).as(String.valueOf(body.get("fixtureKey"))).isEqualTo("UNUSABLE_REFERENCE");
        }
        // The other tenant covers the same credentials and holds none of these entries.
        var foreign = events.createBody(league, "foreign", KICKOFF);
        foreign.put("tenantId", stack.otherTenant);
        assertThat(post(stack.events, OPERATIONS, EVENTS_API, foreign).code()).isEqualTo("UNUSABLE_REFERENCE");
        assertThat(count("event_lifecycle", "SELECT count(*) FROM event WHERE tenant_id = ?", stack.tenant))
                .isEqualTo(before);
    }

    @Test
    void anAcceptedFixtureKeepsItsPinnedReferencesWhenTheCatalogChanges() {
        EventFixtures.League pinned = events.league(league.sport(), "PINNED");
        var body = events.createBody(pinned, "pinned", KICKOFF);
        var first = ok(post(stack.events, OPERATIONS, EVENTS_API, body));
        UUID id = UUID.fromString(first.body().get("id").asString());
        ok(post(
                stack.catalog,
                OPERATIONS,
                SportFixtures.CATALOG + "competitions/" + pinned.competition() + "/archive",
                stack.command("expectedRevision", 1)));

        // A repeat answers from the receipt and does not ask the catalog again.
        assertThat(ok(post(stack.events, OPERATIONS, EVENTS_API, body)).body()).isEqualTo(first.body());
        assertThat(ok(events.read(id, ""))
                        .body()
                        .get("competition")
                        .get("revision")
                        .asInt())
                .isOne();
        assertThat(post(stack.events, OPERATIONS, EVENTS_API, events.createBody(pinned, "later", KICKOFF))
                        .code())
                .isEqualTo("UNUSABLE_REFERENCE");
        body.put("fixtureKey", "changed");
        assertThat(post(stack.events, OPERATIONS, EVENTS_API, body).code()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(post(stack.events, OPERATIONS, EVENTS_API, events.createBody(league, "pinned", KICKOFF))
                        .code())
                .isEqualTo("FIXTURE_KEY_EXISTS");
        assertThat(facts(id)).isOne();
    }

    private static <T> List<T> together(int callers, Supplier<T> call) {
        var running = IntStream.range(0, callers)
                .mapToObj(i -> CompletableFuture.supplyAsync(call))
                .toList();
        return running.stream().map(CompletableFuture::join).toList();
    }

    @Test
    void concurrentCommandsHaveOneEffectAndOneFact() {
        var create = events.createBody(league, "once", KICKOFF);
        var replies = together(6, () -> post(stack.events, OPERATIONS, EVENTS_API, create));
        assertThat(replies).allMatch(reply -> reply.status() == 200);
        assertThat(replies.stream()
                        .map(reply -> reply.body().get("id").asString())
                        .distinct())
                .hasSize(1);
        UUID id = UUID.fromString(replies.getFirst().body().get("id").asString());
        assertThat(facts(id)).isOne();

        events.move(id, "SCHEDULED");
        var starts = together(6, () -> events.status(id, 2, "IN_PROGRESS"));
        assertThat(starts.stream().filter(reply -> reply.status() == 200)).hasSize(1);
        assertThat(starts.stream().filter(reply -> reply.code().equals("STALE_REVISION")))
                .hasSize(5);
        assertThat(facts(id, "EventInProgress")).isOne();
    }

    @Test
    void aCatalogThatGivesNoUsableAnswerStopsTheCommandWithoutAWrite() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        HttpServer broken = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        broken.createContext("/", exchange -> {
            int call = calls.incrementAndGet();
            // In turn: a server error, a success that says nothing, and no answer within the read timeout.
            if (call % 3 == 0) {
                sleep(4_000);
            }
            byte[] body = "{}".getBytes();
            exchange.sendResponseHeaders(call % 3 == 1 ? 500 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        broken.start();
        try (ConfigurableApplicationContext isolated =
                stack.startEvents("http://127.0.0.1:" + broken.getAddress().getPort())) {
            for (int i = 0; i < 3; i++) {
                var reply = post(isolated, OPERATIONS, EVENTS_API, events.createBody(league, "lost-" + i, KICKOFF));
                assertThat(reply.status()).isEqualTo(503);
            }
        } finally {
            broken.stop(0);
        }
        assertThat(count("event_lifecycle", "SELECT count(*) FROM event WHERE fixture_key LIKE 'lost-%'"))
                .isZero();
        assertThat(count("event_lifecycle", "SELECT count(*) FROM command_receipt WHERE response IS NULL"))
                .isZero();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aFactThatCannotBeWrittenUndoesStateHistoryAndReceipt() {
        UUID id = fixture();
        var body = stack.command("expectedRevision", 1, "status", "SCHEDULED");
        CatalogStack.asOwner("event_lifecycle", "REVOKE INSERT ON outbox_event FROM event_lifecycle_app");
        try {
            assertThat(post(stack.events, OPERATIONS, EVENTS_API + "/" + id + "/status", body)
                            .status())
                    .isGreaterThanOrEqualTo(500);
        } finally {
            CatalogStack.asOwner("event_lifecycle", "GRANT INSERT ON outbox_event TO event_lifecycle_app");
        }
        assertThat(events.revision(id)).isOne();
        assertThat(count("event_lifecycle", "SELECT count(*) FROM event_revision WHERE event_id = ?", id))
                .isOne();
        assertThat(count(
                        "event_lifecycle",
                        "SELECT count(*) FROM command_receipt WHERE command_key = ?",
                        body.get("idempotencyKey")))
                .isZero();

        ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + id + "/status", body));
    }

    @Test
    void linksStayAcyclicAlsoUnderConcurrentWrites() {
        UUID a = fixture();
        UUID b = fixture();
        UUID c = fixture();
        ok(events.relate("PARENT_CHILD", a, b));
        ok(events.relate("PARENT_CHILD", b, c));
        assertThat(events.relate("PARENT_CHILD", c, a).code()).isEqualTo("RELATIONSHIP_CYCLE");
        assertThat(events.relate("PARENT_CHILD", a, a).code()).isEqualTo("INVALID_RELATIONSHIP");
        assertThat(events.relate("PARENT_CHILD", a, b).code()).isEqualTo("DUPLICATE_RELATIONSHIP");
        ok(events.relate("RELATED", a, c));
        assertThat(events.relate("RELATED", c, a).code()).isEqualTo("DUPLICATE_RELATIONSHIP");
        assertThat(facts(b, "EventFamilyChanged")).isEqualTo(2);

        for (int round = 0; round < 6; round++) {
            UUID x = fixture();
            UUID y = fixture();
            var forward = CompletableFuture.supplyAsync(() -> events.relate("PARENT_CHILD", x, y));
            var backward = CompletableFuture.supplyAsync(() -> events.relate("PARENT_CHILD", y, x));
            forward.join();
            backward.join();
            assertThat(count(
                            "event_lifecycle",
                            "SELECT count(*) FROM event_relationship WHERE source_id IN (?, ?)",
                            x,
                            y))
                    .isOne();
        }
    }

    @Test
    void theLiveListFollowsTheStatusAcrossCompetitionsAndFiltersAreScoped() {
        UUID sport = events.sport("HOCKEY");
        EventFixtures.League north = events.league(sport, "NORTH");
        EventFixtures.League south = events.league(sport, "SOUTH");
        UUID yesterday = events.create(north, "yesterday", KICKOFF.minusSeconds(86_400));
        UUID today = events.create(south, "today", KICKOFF);
        UUID later = events.create(north, "later", KICKOFF.plusSeconds(3_600));
        events.move(yesterday, "SCHEDULED", "IN_PROGRESS");
        events.move(today, "SCHEDULED", "IN_PROGRESS");
        events.move(later, "SCHEDULED");
        String hockey = "&sportId=" + sport;

        assertThat(events.list("&view=LIVE" + hockey)).containsExactly(yesterday, today);
        assertThat(events.list("&view=UPCOMING" + hockey)).containsExactly(later);
        assertThat(events.list("&view=ALL" + hockey)).containsExactly(yesterday, today, later);
        assertThat(events.list("&view=LIVE&competitionId=" + north.competition()))
                .containsExactly(yesterday);
        assertThat(events.list("&status=IN_PROGRESS&seasonId=" + south.season()))
                .containsExactly(today);
        assertThat(events.list(hockey + "&startFrom=" + KICKOFF + "&startTo=" + KICKOFF.plusSeconds(3_600)))
                .containsExactly(today);
        assertThat(events.list("&sportId=" + UUID.randomUUID())).isEmpty();
        assertThat(events.list("&competitionId=" + north.competition() + "&seasonId=" + south.season()))
                .isEmpty();

        events.move(today, "SUSPENDED");
        assertThat(events.list("&view=LIVE" + hockey)).containsExactly(yesterday);
        events.move(today, "IN_PROGRESS");
        events.move(yesterday, "ENDED");
        assertThat(events.list("&view=LIVE" + hockey)).containsExactly(today);

        String base = EVENTS_API + stack.scopeQuery() + hockey + "&limit=2";
        var first = ok(get(stack.events, OPERATIONS, base)).body();
        var rest = ok(get(
                        stack.events,
                        OPERATIONS,
                        base + "&cursor=" + first.get("next").asString()))
                .body();
        assertThat(EventFixtures.texts(first.get("events"), "id"))
                .containsExactly(yesterday.toString(), today.toString());
        assertThat(EventFixtures.texts(rest.get("events"), "id")).containsExactly(later.toString());
        assertThat(rest.get("next").isNull()).isTrue();

        for (String malformed : List.of(
                "&view=LIVE&status=ENDED",
                "&view=NOW",
                "&status=LIVE",
                "&sportId=abc",
                "&startFrom=" + KICKOFF + "&startTo=" + KICKOFF,
                "&startFrom=yesterday",
                "&cursor=%21%21",
                "&limit=101")) {
            assertThat(get(stack.events, OPERATIONS, EVENTS_API + stack.scopeQuery() + malformed)
                            .status())
                    .as(malformed)
                    .isEqualTo(400);
        }
        String theirs = EVENTS_API + "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book;
        assertThat(ok(get(stack.events, OPERATIONS, theirs + hockey))
                        .body()
                        .get("events")
                        .size())
                .isZero();
        assertThat(get(
                                stack.events,
                                OPERATIONS,
                                theirs.replace(
                                        stack.otherTenant.toString(),
                                        UUID.randomUUID().toString()))
                        .status())
                .isEqualTo(403);
        assertThat(get(stack.events, CatalogStack.EVENTS, EVENTS_API + stack.scopeQuery())
                        .status())
                .isEqualTo(401);
    }

    @Test
    void aFactCarriesItsEnvelopeAndSurvivesARestart() {
        UUID id = fixture();
        events.move(id, "SCHEDULED", "IN_PROGRESS");
        String identity =
                "SELECT ('x' || substr(md5(string_agg(event_id::text || payload_hash, ',' ORDER BY sequence)),"
                        + " 1, 15))::bit(60)::bigint FROM outbox_event WHERE aggregate_id = ?";
        long before = count("event_lifecycle", identity, id);
        var snapshot = ok(events.read(id, "")).body();

        stack.restartEvents();

        assertThat(count("event_lifecycle", identity, id)).isEqualTo(before);
        // The identity of a fact is derived from what it states, so a consumer recognises a repeat.
        assertThat(count(
                        "event_lifecycle",
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'EventInProgress'"
                                + " AND event_id = ?",
                        id,
                        DerivedId.of("event-fact", stack.tenant, id, "EventInProgress", 3)))
                .isOne();
        assertThat(ok(events.read(id, "")).body()).isEqualTo(snapshot);
        assertThat(count(
                        "event_lifecycle",
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'EventInProgress'"
                                + " AND aggregate_version = 3 AND tenant_id = ? AND schema_version = 1"
                                + " AND producer = 'event-lifecycle' AND published_at IS NULL"
                                + " AND payload ->> 'previousStatus' = 'SCHEDULED'"
                                + " AND payload ->> 'status' = 'IN_PROGRESS' AND payload ->> 'sportId' = ?",
                        id,
                        stack.tenant,
                        league.sport().toString()))
                .isOne();
    }

    @Test
    void aReaderCannotWriteAFixtureAndANulNeverReachesTheDatabase() {
        var body = events.createBody(league, "read-only", KICKOFF);
        assertThat(post(stack.events, EVENT_READER, EVENTS_API, body).status()).isEqualTo(403);
        body.put("reason", "a\u0000b");
        assertThat(post(stack.events, OPERATIONS, EVENTS_API, body).status()).isEqualTo(400);
        var sport = stack.command("code", "NUL", "name", "a\u0000b", "definition", SportFixtures.soccer());
        assertThat(post(stack.catalog, OPERATIONS, SportFixtures.CATALOG + "sports", sport)
                        .code())
                .isEqualTo("INVALID_NAME");
    }

    @Test
    void aBlankFilterIsRefusedAndNeverWidensAList() {
        for (String blank : List.of(
                "&sportId=",
                "&competitionId=",
                "&seasonId=",
                "&startFrom=",
                "&startTo=",
                "&cursor=",
                "&status=",
                "&view=",
                "&startFrom=%2B1000000000-01-01T00:00:00Z",
                "&cursor=99999999999999999_0_" + UUID.randomUUID())) {
            assertThat(get(stack.events, OPERATIONS, EVENTS_API + stack.scopeQuery() + blank)
                            .status())
                    .as(blank)
                    .isEqualTo(400);
        }
        assertThat(events.read(fixture(), "&revision=").status()).isEqualTo(400);
    }

    @Test
    void aRepeatedCommandWritesNothingAgainAndALinkStatesItsDirection() {
        UUID parent = fixture();
        UUID child = fixture();
        var status = stack.command("expectedRevision", 1, "status", "SCHEDULED");
        var moved = ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + parent + "/status", status));
        var schedule = stack.command(
                "expectedRevision", 2, "scheduledStart", KICKOFF.plusSeconds(60).toString());
        ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + parent + "/schedule", schedule));
        var link = stack.command(
                "type",
                "PARENT_CHILD",
                "sourceId",
                parent,
                "expectedSourceRevision",
                3,
                "targetId",
                child,
                "expectedTargetRevision",
                1);
        var linked = ok(post(stack.events, OPERATIONS, "/internal/v1/event-relationships", link));
        long written = facts(parent) + facts(child);

        assertThat(ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + parent + "/status", status))
                        .body())
                .isEqualTo(moved.body());
        ok(post(stack.events, OPERATIONS, EVENTS_API + "/" + parent + "/schedule", schedule));
        assertThat(ok(post(stack.events, OPERATIONS, "/internal/v1/event-relationships", link))
                        .body())
                .isEqualTo(linked.body());

        assertThat(facts(parent) + facts(child)).isEqualTo(written);
        assertThat(events.revision(parent)).isEqualTo(4);
        assertThat(count(
                        "event_lifecycle",
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND payload ->> 'sourceEventId' = ?"
                                + " AND payload ->> 'targetEventId' = ? AND recorded_at >= occurred_at",
                        child,
                        parent.toString(),
                        child.toString()))
                .isOne();

        var page = ok(get(
                        stack.events,
                        OPERATIONS,
                        EVENTS_API + "/" + parent + "/history" + stack.scopeQuery() + "&limit=3"))
                .body();
        assertThat(page.get("entries").size()).isEqualTo(3);
        assertThat(page.get("next").asInt()).isEqualTo(3);

        String theirs = "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book;
        for (String path : List.of("/" + parent, "/" + parent + "/history")) {
            assertThat(get(stack.events, OPERATIONS, EVENTS_API + path + theirs).status())
                    .isEqualTo(404);
        }
        var foreign = stack.command("expectedRevision", 4, "status", "IN_PROGRESS");
        foreign.put("tenantId", stack.otherTenant);
        assertThat(post(stack.events, OPERATIONS, EVENTS_API + "/" + parent + "/status", foreign)
                        .status())
                .isEqualTo(404);
    }

    @Test
    void theDatabaseKeepsHistory() throws SQLException {
        UUID id = fixture();
        for (String role : List.of("app", "owner")) {
            try (var connection = CatalogStack.connect("event_lifecycle", role);
                    var statement = connection.createStatement()) {
                assertThatThrownBy(() -> statement.execute("DELETE FROM event_revision WHERE event_id = '" + id + "'"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.execute("UPDATE event SET revision = 9 WHERE id = '" + id + "'"))
                        .isInstanceOf(SQLException.class);
            }
        }
    }
}
