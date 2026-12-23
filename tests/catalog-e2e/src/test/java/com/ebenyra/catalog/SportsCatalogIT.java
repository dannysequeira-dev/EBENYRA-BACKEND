package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.count;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.SportFixtures.CATALOG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** S06 over HTTP against PostgreSQL: versioned definitions, references, replay, concurrency and isolation. */
class SportsCatalogIT {

    private static CatalogStack stack;
    private static SportFixtures sports;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        sports = new SportFixtures(stack);
    }

    @AfterAll
    static void stop() {
        stack.close();
    }

    private static String entryPath(String collection, UUID id) {
        return CATALOG + collection + "/" + id;
    }

    private static CatalogStack.Response read(String collection, UUID id, String more) {
        return get(stack.catalog, OPERATIONS, entryPath(collection, id) + stack.scopeQuery() + more);
    }

    private static long facts(UUID aggregate, String type) {
        return count(
                "sports_catalog",
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = ?",
                aggregate,
                type);
    }

    @Test
    void anIncompleteDraftCannotBeActivatedAndARevisionKeepsItsHistory() {
        UUID sport = sports.create("sports", null, "SOCCER", Map.of());

        var refused = sports.activate("sports", sport, 1);
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.code()).isEqualTo("INVALID_DEFINITION");

        ok(post(
                stack.catalog,
                OPERATIONS,
                entryPath("sports", sport) + "/revisions",
                stack.command("expectedRevision", 1, "name", "Soccer", "definition", SportFixtures.soccer())));
        ok(sports.activate("sports", sport, 2));

        assertThat(read("sports", sport, "").body().get("revision").get("name").asString())
                .isEqualTo("Soccer");
        var first = ok(read("sports", sport, "&revision=1"));
        assertThat(first.body().get("revision").get("state").asString()).isEqualTo("DRAFT");
        assertThat(facts(sport, "SportRegistered")).isOne();
        assertThat(facts(sport, "CatalogSchemaUpdated")).isOne();
    }

    @Test
    void aCycleOfPeriodsOrAForeignMemberCannotBecomeActive() {
        var cycle = Map.of(
                "scoring", Map.of("unit", "POINTS", "value", "COUNT"),
                "periods",
                        List.of(
                                Map.of("code", "A", "parent", "B", "clock", "NONE"),
                                Map.of("code", "B", "parent", "A", "clock", "NONE")));
        UUID broken = sports.create("sports", null, "BROKEN", cycle);
        assertThat(sports.activate("sports", broken, 1).code()).isEqualTo("INVALID_DEFINITION");

        UUID tennis = sports.active("sports", null, "TENNIS", SportFixtures.soccer());
        UUID chess = sports.active("sports", null, "CHESS", SportFixtures.soccer());
        UUID stranger = sports.individual(chess, "STRANGER");
        UUID team =
                sports.create("participants", tennis, "PAIR", Map.of("type", "TEAM", "rosterIds", List.of(stranger)));

        assertThat(sports.activate("participants", team, 1).code()).isEqualTo("UNUSABLE_REFERENCE");
    }

    @Test
    void aSeasonListsActiveParticipantsAndAnArchiveStopsOnlyNewUse() {
        UUID sport = sports.active("sports", null, "FOOTBALL", SportFixtures.soccer());
        UUID player = sports.individual(sport, "PLAYER-1");
        UUID home = sports.team(sport, "HOME", player);
        UUID away = sports.team(sport, "AWAY");
        UUID league = sports.active("competitions", sport, "LEAGUE", Map.of());
        UUID season = sports.active("seasons", league, "2026", Map.of("participantIds", List.of(home, away)));

        ok(post(
                stack.catalog,
                OPERATIONS,
                entryPath("participants", home) + "/archive",
                stack.command("expectedRevision", 1)));

        assertThat(ok(read("participants", home, "&revision=1"))
                        .body()
                        .get("entry")
                        .get("archived")
                        .asBoolean())
                .isTrue();
        assertThat(ok(read("seasons", season, ""))
                        .body()
                        .get("revision")
                        .get("definition")
                        .toString())
                .contains(home.toString());
        UUID next = sports.create("seasons", league, "2027", Map.of("participantIds", List.of(home)));
        assertThat(sports.activate("seasons", next, 1).code()).isEqualTo("UNUSABLE_REFERENCE");
        assertThat(facts(home, "ParticipantChanged")).isEqualTo(2);
        assertThat(facts(league, "CompetitionPublished")).isOne();
    }

    @Test
    void aRepeatedCommandAnswersAsTheFirstOneAndAChangedOneIsRefused() {
        var body = stack.command("code", "REPLAY", "name", "Replay", "definition", SportFixtures.soccer());

        var first = ok(post(stack.catalog, OPERATIONS, CATALOG + "sports", body));
        var again = ok(post(stack.catalog, OPERATIONS, CATALOG + "sports", body));
        body.put("name", "Another");
        var changed = post(stack.catalog, OPERATIONS, CATALOG + "sports", body);
        var sameCode = post(
                stack.catalog,
                OPERATIONS,
                CATALOG + "sports",
                stack.command("code", "REPLAY", "name", "Replay", "definition", Map.of()));

        String id = first.body().get("entry").get("id").asString();
        assertThat(again.body().get("entry").get("id").asString()).isEqualTo(id);
        assertThat(changed.code()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(sameCode.code()).isEqualTo("CODE_ALREADY_EXISTS");
        assertThat(facts(UUID.fromString(id), "SportRegistered")).isOne();
    }

    @Test
    void aRepeatAnswersWhatTheFirstCallAnsweredEvenAfterLaterChanges() {
        var body = stack.command("code", "LATER", "name", "Later", "definition", SportFixtures.soccer());
        var first = ok(post(stack.catalog, OPERATIONS, CATALOG + "sports", body));
        UUID id = UUID.fromString(first.body().get("entry").get("id").asString());
        ok(sports.activate("sports", id, 1));
        ok(post(stack.catalog, OPERATIONS, entryPath("sports", id) + "/archive", stack.command("expectedRevision", 1)));

        var again = ok(post(stack.catalog, OPERATIONS, CATALOG + "sports", body));

        assertThat(again.body()).isEqualTo(first.body());
        assertThat(again.body().get("revision").get("state").asString()).isEqualTo("DRAFT");
    }

    @Test
    void nothingNewIsBuiltUnderAnArchivedSport() {
        UUID sport = sports.active("sports", null, "GONE", SportFixtures.soccer());
        UUID league = sports.active("competitions", sport, "STILL-ACTIVE", Map.of());
        UUID member = sports.individual(sport, "STILL-ACTIVE-PLAYER");
        UUID draft = sports.create("seasons", league, "DRAFTED", Map.of("participantIds", List.of(member)));
        ok(post(
                stack.catalog,
                OPERATIONS,
                entryPath("sports", sport) + "/archive",
                stack.command("expectedRevision", 1)));

        assertThat(sports.activate("seasons", draft, 1).code()).isEqualTo("UNUSABLE_REFERENCE");
        assertThat(post(
                                stack.catalog,
                                OPERATIONS,
                                CATALOG + "seasons",
                                stack.command("parentId", league, "code", "NEW", "name", "New", "definition", Map.of()))
                        .code())
                .isEqualTo("PARENT_ARCHIVED");
        assertThat(facts(sport, "CatalogSchemaUpdated")).isEqualTo(2);
    }

    /** Whichever commits first, an active season never refers to a participant that was archived before it. */
    @Test
    void anArchiveAndAnActivationThatRefersToItDoNotPassEachOther() {
        UUID sport = sports.active("sports", null, "RACING", SportFixtures.soccer());
        UUID league = sports.active("competitions", sport, "RACING-LEAGUE", Map.of());
        for (int round = 0; round < 8; round++) {
            UUID member = sports.individual(sport, "RUNNER-" + round);
            UUID season = sports.create("seasons", league, "S-" + round, Map.of("participantIds", List.of(member)));

            var archive = CompletableFuture.supplyAsync(() -> post(
                    stack.catalog,
                    OPERATIONS,
                    entryPath("participants", member) + "/archive",
                    stack.command("expectedRevision", 1)));
            var activation = CompletableFuture.supplyAsync(() -> sports.activate("seasons", season, 1));

            ok(archive.join());
            if (activation.join().status() == 200) {
                // The activation held its share of the member first: it committed before the archive did.
                assertThat(count(
                                "sports_catalog",
                                "SELECT count(*) FROM catalog_revision r, catalog_entry e WHERE r.entry_id = ?"
                                        + " AND e.id = ? AND r.activated_at <= e.archived_at",
                                season,
                                member))
                        .isOne();
            } else {
                assertThat(activation.join().code()).isEqualTo("UNUSABLE_REFERENCE");
            }
        }
    }

    @Test
    void anActiveParticipantKeepsItsType() {
        UUID sport = sports.active("sports", null, "TYPED", SportFixtures.soccer());
        UUID player = sports.individual(sport, "STAYS");
        ok(post(
                stack.catalog,
                OPERATIONS,
                entryPath("participants", player) + "/revisions",
                stack.command("expectedRevision", 1, "name", "Now a team", "definition", Map.of("type", "TEAM"))));

        assertThat(sports.activate("participants", player, 2).code()).isEqualTo("PARTICIPANT_TYPE_FIXED");
    }

    @Test
    void anotherTenantCanNeitherSeeNorChangeNorReferToAnEntry() {
        UUID sport = sports.active("sports", null, "PRIVATE", SportFixtures.soccer());
        var foreign = stack.command("expectedRevision", 1);
        foreign.put("tenantId", stack.otherTenant);
        String theirs = "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book;

        assertThat(post(stack.catalog, OPERATIONS, entryPath("sports", sport) + "/archive", foreign)
                        .status())
                .isEqualTo(404);
        var child = stack.command("parentId", sport, "code", "INTRUDER", "name", "Intruder", "definition", Map.of());
        child.put("tenantId", stack.otherTenant);
        assertThat(post(stack.catalog, OPERATIONS, CATALOG + "competitions", child)
                        .status())
                .isEqualTo(404);
        assertThat(ok(get(stack.catalog, OPERATIONS, CATALOG + "sports" + theirs))
                        .body()
                        .get("entries")
                        .toString())
                .doesNotContain(sport.toString());
        assertThat(ok(get(stack.catalog, OPERATIONS, CATALOG + "sports" + theirs + "&after=" + sport))
                        .body()
                        .get("entries")
                        .size())
                .isZero();
    }

    private static List<CatalogStack.Response> together(int callers, Supplier<CatalogStack.Response> call) {
        var running = IntStream.range(0, callers)
                .mapToObj(i -> CompletableFuture.supplyAsync(call))
                .toList();
        return new ArrayList<>(running.stream().map(CompletableFuture::join).toList());
    }

    @Test
    void concurrentCommandsHaveOneEffect() {
        var repeated = stack.command("code", "ONCE", "name", "Once", "definition", Map.of());
        var replies = together(6, () -> post(stack.catalog, OPERATIONS, CATALOG + "sports", repeated));
        assertThat(replies).allMatch(reply -> reply.status() == 200);
        assertThat(replies.stream()
                        .map(reply -> reply.body().get("entry").get("id").asString())
                        .distinct())
                .hasSize(1);

        var competing = together(
                6,
                () -> post(
                        stack.catalog,
                        OPERATIONS,
                        CATALOG + "sports",
                        stack.command("code", "RACE", "name", "Race", "definition", Map.of())));
        assertThat(competing.stream().filter(reply -> reply.status() == 200)).hasSize(1);
        assertThat(competing.stream().filter(reply -> reply.code().equals("CODE_ALREADY_EXISTS")))
                .hasSize(5);

        UUID sport =
                UUID.fromString(replies.getFirst().body().get("entry").get("id").asString());
        var revisions = together(
                6,
                () -> post(
                        stack.catalog,
                        OPERATIONS,
                        entryPath("sports", sport) + "/revisions",
                        stack.command("expectedRevision", 1, "name", "Next", "definition", Map.of())));
        assertThat(revisions.stream().filter(reply -> reply.status() == 200)).hasSize(1);
        assertThat(revisions.stream().filter(reply -> reply.code().equals("STALE_REVISION")))
                .hasSize(5);
    }

    @Test
    void theScopeAndPermissionOfTheCredentialDecide() {
        UUID sport = sports.create("sports", null, "SCOPED", Map.of());
        String path = entryPath("sports", sport);

        assertThat(get(stack.catalog, null, path + stack.scopeQuery()).status()).isEqualTo(401);
        assertThat(get(stack.catalog, CatalogStack.EVENTS, path + stack.scopeQuery())
                        .status())
                .isEqualTo(200);
        assertThat(post(
                                stack.catalog,
                                CatalogStack.EVENTS,
                                CATALOG + "sports",
                                stack.command("code", "NOPE", "name", "Nope", "definition", Map.of()))
                        .status())
                .isEqualTo(403);
        assertThat(get(stack.catalog, OPERATIONS, path + "?tenantId=" + UUID.randomUUID() + "&bookId=" + stack.book)
                        .status())
                .isEqualTo(403);
        assertThat(get(stack.catalog, OPERATIONS, path + "?tenantId=" + stack.otherTenant + "&bookId=" + stack.book)
                        .status())
                .isEqualTo(404);
        assertThat(post(stack.catalog, OPERATIONS, CATALOG + "sports", "{\"surprise\":1}")
                        .status())
                .isEqualTo(400);
    }

    @Test
    void aListIsBoundedAndStable() {
        UUID sport = sports.active("sports", null, "PAGED", SportFixtures.soccer());
        for (String code : List.of("C", "A", "B")) {
            sports.create("competitions", sport, code, Map.of());
        }
        String base = CATALOG + "competitions" + stack.scopeQuery() + "&parentId=" + sport + "&limit=2";

        var first = ok(get(stack.catalog, OPERATIONS, base));
        var rest = ok(get(
                stack.catalog,
                OPERATIONS,
                base + "&after=" + first.body().get("next").asString()));

        assertThat(first.body()
                        .get("entries")
                        .valueStream()
                        .map(e -> e.get("code").asString()))
                .containsExactly("A", "B");
        assertThat(rest.body()
                        .get("entries")
                        .valueStream()
                        .map(e -> e.get("code").asString()))
                .containsExactly("C");
        assertThat(rest.body().get("next").isNull()).isTrue();
        assertThat(get(stack.catalog, OPERATIONS, base.replace("limit=2", "limit=101"))
                        .status())
                .isEqualTo(400);
    }

    /** The ORM writes and the SQL writes are one transaction: a fact that cannot be kept undoes all of it. */
    @Test
    void aFactThatCannotBeWrittenUndoesTheChangeAndItsReceipt() {
        var body = stack.command("code", "ATOMIC", "name", "Atomic", "definition", Map.of());
        CatalogStack.asOwner("sports_catalog", "REVOKE INSERT ON outbox_event FROM sports_catalog_app");
        try {
            assertThat(post(stack.catalog, OPERATIONS, CATALOG + "sports", body).status())
                    .isGreaterThanOrEqualTo(500);
        } finally {
            CatalogStack.asOwner("sports_catalog", "GRANT INSERT ON outbox_event TO sports_catalog_app");
        }
        assertThat(count("sports_catalog", "SELECT count(*) FROM catalog_entry WHERE tenant_id = ?", stack.tenant))
                .isEqualTo(count(
                        "sports_catalog",
                        "SELECT count(*) FROM catalog_entry WHERE tenant_id = ? AND code <> 'ATOMIC'",
                        stack.tenant));
        assertThat(count(
                        "sports_catalog",
                        "SELECT count(*) FROM command_receipt WHERE tenant_id = ? AND command_key = ?",
                        stack.tenant,
                        body.get("idempotencyKey")))
                .isZero();

        ok(post(stack.catalog, OPERATIONS, CATALOG + "sports", body));
    }

    @Test
    void theDatabaseKeepsAnActiveRevisionUnchanged() throws SQLException {
        UUID sport = sports.active("sports", null, "KEPT", SportFixtures.soccer());

        for (String role : List.of("app", "owner")) {
            try (var connection = CatalogStack.connect("sports_catalog", role);
                    var statement = connection.createStatement()) {
                assertThatThrownBy(() -> statement.execute(
                                "UPDATE catalog_revision SET state = 'DRAFT' WHERE entry_id = '" + sport + "'"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() ->
                                statement.execute("DELETE FROM catalog_revision WHERE entry_id = '" + sport + "'"))
                        .isInstanceOf(SQLException.class);
            }
        }
    }
}
