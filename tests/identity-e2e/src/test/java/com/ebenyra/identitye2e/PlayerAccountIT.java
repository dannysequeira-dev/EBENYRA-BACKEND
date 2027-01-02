package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.PlayerStack.accepted;
import static com.ebenyra.identitye2e.PlayerStack.body;
import static com.ebenyra.identitye2e.PlayerStack.count;
import static com.ebenyra.identitye2e.PlayerStack.ok;
import static com.ebenyra.identitye2e.PlayerStack.refused;
import static com.ebenyra.identitye2e.PlayerStack.staff;
import static com.ebenyra.identitye2e.PlayerStack.value;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Accounts, restrictions, closure, cases, two-person changes and the reads of staff (A-PLY, A-STF-09). */
// The held lock is the barrier: it is closed and never read.
@SuppressWarnings("try")
class PlayerAccountIT {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PlayerAccountIT.class);

    private static final long BLOCK = 1_000_000;

    private final PlayerStack stack = PlayerStack.shared();

    private static PlayerStack.Actor support(PlayerStack.Group group, UUID book) {
        return staff(
                group.tenant(),
                book,
                "players:read",
                "players:reveal",
                "players:profile.write",
                "players:restrict",
                "players:restrict.commercial");
    }

    private static PlayerStack.Actor compliance(PlayerStack.Group group, UUID book) {
        return staff(group.tenant(), book, "players:read", "players:restrict", "players:restrict.compliance");
    }

    private static PlayerStack.Actor officer(PlayerStack.Group group) {
        return staff(
                group.tenant(),
                null,
                "players:read",
                "players:cross-book.read",
                "players:case.open",
                "players:restrict",
                "players:restrict.protective",
                "players:restrict.compliance");
    }

    private static PlayerStack.Actor releaser(PlayerStack.Group group, UUID book) {
        return staff(group.tenant(), book, "players:release", "players:close", "players:agent.assign", "players:read");
    }

    private static String state(PlayerStack.Actor player) {
        return value("SELECT state FROM player_account WHERE id = ?", player.account());
    }

    private UUID restrict(
            PlayerStack.Actor by, PlayerStack.Actor player, String path, String level, String... operations) {
        return ok(stack.post(
                        by,
                        "/" + player.account() + path,
                        body(
                                "restrictionClass",
                                level,
                                "operations",
                                operations.length == 0 ? null : List.of(operations),
                                "reasonCode",
                                "SYNTHETIC_REASON")))
                .id("restrictionId");
    }

    /** A-PLY-01: one identity, three books, three accounts whose identity never changes. */
    @Test
    void oneIdentityHasAnAccountOfItsOwnInEachBook() {
        var group = PlayerStack.group();
        long epoch = count("SELECT epoch FROM security_epoch");
        for (int i = 1; i < 3; i++) {
            PlayerStack.asOwner("INSERT INTO book_number VALUES ('" + group.tenant() + "', '"
                    + group.books().get(i) + "', " + epoch + ", " + (i + 1) + "001, 0)");
        }
        UUID subject = UUID.randomUUID();
        List<PlayerStack.Actor> accounts = group.books().stream()
                .map(book -> stack.join(group, book, subject))
                .toList();

        assertThat(accounts.stream().map(PlayerStack.Actor::account).distinct()).hasSize(3);
        long gap = (epoch - 1) * BLOCK;
        assertThat(accounts.stream()
                        .map(actor -> ok(stack.get(actor, "/me"))
                                .body()
                                .path("number")
                                .asLong()))
                .containsExactly(1001 + gap, 2001 + gap, 3001 + gap);

        UUID account = accounts.getFirst().account();
        for (String change : List.of("number = 7", "subject_id = gen_random_uuid()", "book_id = gen_random_uuid()")) {
            String sql = "UPDATE player_account SET " + change + ", version = version + 1 WHERE id = '" + account + "'";
            assertThatThrownBy(() -> PlayerStack.as("app", "SET ebenyra.tenant = 'platform'", sql))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");
            assertThatThrownBy(() -> PlayerStack.asOwner(sql)).hasStackTraceContaining("identity of an account");
        }
    }

    /** ADR-008: the runtime role sees the accounts of the tenant that the transaction names, and of no other. */
    @Test
    void rowLevelSecurityShowsOneTenantItsOwnAccountsOnly() throws SQLException {
        var group = PlayerStack.group();
        stack.join(group);
        String sql = "SELECT count(*) FROM player_account WHERE tenant_id = '" + group.tenant() + "'";
        try (var connection = PlayerStack.connect("app");
                var statement = connection.createStatement()) {
            for (var expected : Map.of(
                            "",
                            0,
                            UUID.randomUUID().toString(),
                            0,
                            group.tenant().toString(),
                            1,
                            "platform",
                            1)
                    .entrySet()) {
                statement.execute("SET ebenyra.tenant = '" + expected.getKey() + "'");
                try (var rows = statement.executeQuery(sql)) {
                    rows.next();
                    assertThat(rows.getInt(1)).as(expected.getKey()).isEqualTo(expected.getValue());
                }
            }
        }
    }

    /** A-PLY-02: parallel joins and repeated commands give one account. */
    @Test
    void parallelJoinsAndRepeatsGiveOneAccount() {
        var group = PlayerStack.group();
        var player = PlayerStack.player(group.tenant(), group.a(), UUID.randomUUID());
        Map<String, Object> first = body("acceptTerms", true, "termsVersion", PlayerStack.TERMS);

        List<CompletableFuture<PlayerStack.Response>> joins;
        try (var held = new PlayerStack.Held("SELECT epoch FROM security_epoch FOR UPDATE")) {
            joins = IntStream.range(0, 4)
                    .mapToObj(i -> CompletableFuture.supplyAsync(() -> stack.post(
                            player,
                            "/me",
                            i == 0 ? first : body("acceptTerms", true, "termsVersion", PlayerStack.TERMS))))
                    .toList();
            PlayerStack.awaitBlocked(4);
        }
        List<String> accounts = joins.stream()
                .map(CompletableFuture::join)
                .map(answer -> ok(answer).text("accountId"))
                .distinct()
                .toList();

        assertThat(accounts).hasSize(1);
        assertThat(count("SELECT count(*) FROM player_account WHERE subject_id = ?", player.subject()))
                .isOne();
        assertThat(count(
                        "SELECT count(*) FROM outbox_event WHERE event_type = 'PlayerAccountOpened' "
                                + "AND aggregate_id = ?",
                        UUID.fromString(accounts.getFirst())))
                .isOne();
        assertThat(ok(stack.post(player, "/me", first)).text("accountId")).isEqualTo(accounts.getFirst());
        var other = PlayerStack.player(group.tenant(), group.b(), player.subject());
        // The same key of the same person in another book is another command.
        assertThat(ok(stack.post(other, "/me", first)).text("accountId")).isNotEqualTo(accounts.getFirst());
    }

    /** A-PLY-05 and C4 clarification 2: a suspension in one book leaves the others; each class needs its permission. */
    @Test
    void aSuspensionStaysInItsBookAndEveryClassNeedsItsPermission() {
        var group = PlayerStack.group();
        UUID subject = UUID.randomUUID();
        var inA = stack.join(group, group.a(), subject);
        var inB = stack.join(group, group.b(), subject);
        var inC = stack.join(group, group.c(), subject);
        var support = support(group, group.b());

        for (String level : List.of("COMPLIANCE", "PROTECTIVE")) {
            refused(
                    stack.post(
                            support,
                            "/" + inB.account() + "/suspension",
                            body("restrictionClass", level, "reasonCode", "SYNTHETIC_REASON")),
                    403,
                    "FORBIDDEN");
        }
        refused(
                stack.post(
                        support.without("players:restrict"),
                        "/" + inB.account() + "/suspension",
                        body("restrictionClass", "COMMERCIAL", "reasonCode", "SYNTHETIC_REASON")),
                403,
                "FORBIDDEN");
        restrict(support, inB, "/suspension", "COMMERCIAL");

        assertThat(List.of(state(inA), state(inB), state(inC))).containsExactly("OPEN", "SUSPENDED", "OPEN");
        assertThat(ok(stack.get(inA, "/me")).text("state")).isEqualTo("OPEN");
        assertThat(ok(stack.get(inB, "/me")).text("state")).isEqualTo("SUSPENDED");
    }

    /** A-PLY-11, A-STF-09 and A-PRT-01: one person restricts, two lift what is commercial, nobody lifts the rest. */
    @Test
    void twoPeopleLiftACommercialRestrictionAndNobodyLiftsTheOthers() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        UUID commercial = restrict(support(group, group.a()), player, "/restrictions", "COMMERCIAL", "WAGER");
        UUID compliant = restrict(compliance(group, group.a()), player, "/restrictions", "COMPLIANCE", "DEPOSIT");
        UUID protective = restrict(officer(group), player, "/restrictions", "PROTECTIVE", "ALL");
        var one = releaser(group, group.a());
        var two = releaser(group, group.a());

        for (UUID kept : List.of(compliant, protective)) {
            refused(
                    stack.post(one, "/" + player.account() + "/lifting", body("restrictionId", kept)),
                    409,
                    "RESTRICTED_BY_OWNER");
            assertThatThrownBy(() -> PlayerStack.asOwner("UPDATE account_restriction SET lifted_at = now(), "
                            + "lift_requester = 'a', lift_approver = 'b' WHERE id = '" + kept + "'"))
                    .hasStackTraceContaining("this restriction stays");
        }
        var requested =
                accepted(stack.post(one, "/" + player.account() + "/lifting", body("restrictionId", commercial)));
        assertThat(ok(stack.get(two, "/changes/" + requested.text("changeId"))).text("digest"))
                .isEqualTo(requested.text("digest"));

        refused(stack.decide(one, requested, "lifting", true), 409, "SAME_PRINCIPAL");
        refused(
                stack.post(
                        two,
                        "/lifting-changes/" + requested.text("changeId") + "/decision",
                        body("digest", "0".repeat(64), "approve", true)),
                409,
                "CONTENT_CHANGED");
        refused(stack.decide(two, requested, "reopening", true), 404, "NOT_FOUND");
        PlayerStack.PEERS.standing = "DENIED";
        refused(stack.decide(two, requested, "lifting", true), 409, "REQUESTER_NOT_AUTHORIZED");
        PlayerStack.PEERS.standing = "AUTHORIZED";
        PlayerStack.PEERS.identityDown = true;
        refused(stack.decide(two, requested, "lifting", true), 503, "AUTHORITY_UNAVAILABLE");
        PlayerStack.PEERS.identityDown = false;
        assertThat(count("SELECT count(*) FROM account_restriction WHERE id = ? AND lifted_at IS NULL", commercial))
                .isOne();

        List<CompletableFuture<PlayerStack.Response>> decisions;
        var three = releaser(group, group.a());
        try (var held = new PlayerStack.Held(
                "SELECT 1 FROM change_request WHERE id = '" + requested.text("changeId") + "' FOR UPDATE")) {
            decisions = List.of(two, three).stream()
                    .map(who -> CompletableFuture.supplyAsync(() -> stack.decide(who, requested, "lifting", true)))
                    .toList();
            PlayerStack.awaitBlocked(2);
        }
        assertThat(decisions.stream().map(CompletableFuture::join).map(answer -> answer.status() + " " + answer.code()))
                .containsExactlyInAnyOrder("200 ", "409 CHANGE_DECIDED");
        assertThat(count(
                        "SELECT count(*) FROM account_restriction WHERE account_id = ? AND lifted_at IS NULL",
                        player.account()))
                .isEqualTo(2);
        assertThat(state(player)).isEqualTo("RESTRICTED");
    }

    /** A-PLY-10 and A-PRT-01: closing keeps history, joining never reopens, two people reopen what staff closed. */
    @Test
    void closingKeepsHistoryAndOnlyWhatStaffClosedIsReopened() {
        var group = PlayerStack.group();
        var one = releaser(group, group.a());
        var two = releaser(group, group.a());
        Map<String, Object> join = body("acceptTerms", true, "termsVersion", PlayerStack.TERMS);

        var byPlayer = stack.join(group);
        ok(stack.post(byPlayer, "/me/closure", body("reasonCode", "NO_LONGER_WANTED")));
        refused(stack.post(byPlayer, "/me", join), 409, "ALREADY_CLOSED");
        refused(stack.post(one, "/" + byPlayer.account() + "/reopening", body()), 409, "NOT_REOPENABLE");
        var view = ok(stack.get(byPlayer, "/me")).body();
        assertThat(view.path("closedBy").asString("")).isEqualTo("BY_PLAYER");
        assertThat(view.path("obligations").asString("")).isEqualTo("UNKNOWN");
        assertThat(view.path("history").size()).isEqualTo(2);

        var byStaff = stack.join(group);
        UUID kept = restrict(support(group, group.a()), byStaff, "/restrictions", "COMMERCIAL", "DEPOSIT");
        var closing = accepted(stack.post(
                one,
                "/" + byStaff.account() + "/closure",
                body("closedBy", "BY_STAFF", "reasonCode", "SYNTHETIC_REASON")));
        ok(stack.decide(two, closing, "closure", true));
        refused(
                stack.post(byStaff, "/me", body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)),
                409,
                "ALREADY_CLOSED");
        var reopening = accepted(stack.post(one, "/" + byStaff.account() + "/reopening", body()));
        ok(stack.decide(two, reopening, "reopening", true));

        assertThat(state(byStaff)).isEqualTo("SUSPENDED");
        assertThat(ok(stack.get(byStaff, "/me")).text("accountId"))
                .isEqualTo(byStaff.account().toString());
        assertThat(count("SELECT count(*) FROM account_restriction WHERE id = ? AND lifted_at IS NULL", kept))
                .isOne();

        var protectedOne = stack.join(group);
        restrict(compliance(group, group.a()), protectedOne, "/restrictions", "COMPLIANCE", "WAGER");
        var second = accepted(stack.post(
                one,
                "/" + protectedOne.account() + "/closure",
                body("closedBy", "BY_STAFF", "reasonCode", "SYNTHETIC_REASON")));
        ok(stack.decide(two, second, "closure", true));
        refused(stack.post(one, "/" + protectedOne.account() + "/reopening", body()), 409, "NOT_REOPENABLE");
    }

    /** F012-03: a protective closure protects the identity, in every book, and two people with that class decide it. */
    @Test
    void aProtectiveClosureProtectsTheIdentity() {
        var group = PlayerStack.group();
        UUID subject = UUID.randomUUID();
        var inA = stack.join(group, group.a(), subject);
        var inB = stack.join(group, group.b(), subject);
        closeByStaff(group, inB);

        var one = protector(group, group.a());
        var two = protector(group, group.a());
        var closing = accepted(stack.post(
                one,
                "/" + inA.account() + "/closure",
                body("closedBy", "PROTECTIVE", "reasonCode", "SYNTHETIC_CONCERN")));
        refused(stack.decide(releaser(group, group.a()), closing, "closure", true), 403, "FORBIDDEN");
        PlayerStack.PEERS.lacking = "players:restrict.protective";
        refused(stack.decide(two, closing, "closure", true), 409, "REQUESTER_NOT_AUTHORIZED");
        PlayerStack.PEERS.lacking = "";
        ok(stack.decide(two, closing, "closure", true));

        assertThat(count(
                        "SELECT count(*) FROM account_restriction WHERE account_id = ? AND class = 'PROTECTIVE' "
                                + "AND lifted_at IS NULL",
                        inA.account()))
                .isOne();
        var later = stack.join(group, group.c(), subject);
        assertThat(state(later)).isEqualTo("RESTRICTED");
        var releaser = releaser(group, group.b());
        refused(stack.post(releaser, "/" + inB.account() + "/reopening", body()), 409, "NOT_REOPENABLE");
    }

    /** Why an account is restricted or was closed is read only with the permission of that class. */
    @Test
    void reasonsOfProtectionAndComplianceReachNeitherThePlayerNorOtherStaff() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        var reader = staff(group.tenant(), group.a(), "players:read");
        var officer =
                staff(group.tenant(), group.a(), "players:read", "players:restrict", "players:restrict.protective");
        ok(stack.post(
                officer,
                "/" + player.account() + "/restrictions",
                body(
                        "restrictionClass",
                        "PROTECTIVE",
                        "operations",
                        List.of("WAGER"),
                        "reasonCode",
                        "SECRET_CONCERN")));

        var own = ok(stack.get(player, "/me")).body();
        assertThat(own.toString()).doesNotContain("SECRET_CONCERN", "PROTECTIVE");
        assertThat(own.path("restrictions").get(0).path("operations").get(0).asString())
                .isEqualTo("WAGER");
        assertThat(own.path("restrictions").get(0).path("reasonCode").asString())
                .isEqualTo("NOT_DISCLOSED");
        assertThat(ok(stack.get(reader, "/" + player.account())).body().toString())
                .doesNotContain("SECRET_CONCERN")
                .contains("NOT_DISCLOSED");
        assertThat(ok(stack.get(officer, "/" + player.account())).body().toString())
                .contains("SECRET_CONCERN")
                .doesNotContain("NOT_DISCLOSED");

        var one = protector(group, group.a());
        var closing = accepted(stack.post(
                one,
                "/" + player.account() + "/closure",
                body("closedBy", "PROTECTIVE", "reasonCode", "SECRET_CLOSURE")));
        var blind = releaser(group, group.a());
        assertThat(ok(stack.get(blind, "/changes/" + closing.text("changeId")))
                        .body()
                        .toString())
                .doesNotContain("SECRET_CLOSURE", "PROTECTIVE");
        ok(stack.decide(protector(group, group.a()), closing, "closure", true));

        assertThat(ok(stack.get(player, "/me")).body().toString()).doesNotContain("SECRET_", "PROTECTIVE");
        // Staff still see the class of a restriction, which says who may act on it, and no reason.
        var blindView = ok(stack.get(reader, "/" + player.account())).body();
        assertThat(blindView.toString()).doesNotContain("SECRET_");
        assertThat(blindView.path("closedBy").asString()).isEqualTo("NOT_DISCLOSED");
        assertThat(blindView.path("closedReason").asString()).isEqualTo("NOT_DISCLOSED");
        assertThat(ok(stack.get(reader, "?limit=50")).body().toString()).doesNotContain("PROTECTIVE");
        var seen = ok(stack.get(officer, "/" + player.account())).body();
        assertThat(seen.path("closedBy").asString()).isEqualTo("PROTECTIVE");
        assertThat(seen.path("closedReason").asString()).isEqualTo("SECRET_CLOSURE");
    }

    /** A key of a command is one caller's in one book: the same key of another answers and refuses nothing. */
    @Test
    void anIdempotencyKeyBelongsToItsCallerAndBook() {
        var group = PlayerStack.group();
        UUID subject = UUID.randomUUID();
        var inA = stack.join(group, group.a(), subject);
        var inB = stack.join(group, group.b(), subject);
        var other = stack.join(group);
        Map<String, Object> request = body("preferences", Map.of("locale", "es-AR"));

        for (var actor : List.of(inA, inB, other)) {
            ok(stack.post(actor, "/me/preferences", request));
            assertThat(ok(stack.get(actor, "/me/preferences")).text("locale")).isEqualTo("es-AR");
        }
        var changed = new java.util.LinkedHashMap<>(request);
        changed.put("preferences", Map.of("locale", "en-US"));
        refused(stack.post(inA, "/me/preferences", changed), 409, "IDEMPOTENCY_CONFLICT");
    }

    /** What a receipt keeps of private fields cannot be tested against a guess without the key. */
    @Test
    void theFingerprintOfPrivateContentTakesAKey() {
        byte[] first = new byte[32];
        byte[] second = new byte[32];
        second[0] = 1;
        var encoder = java.util.Base64.getEncoder();
        var keys = Map.of(1, encoder.encodeToString(first), 2, encoder.encodeToString(second));
        var one = new com.ebenyra.playeraccount.adapter.out.crypto.AesSealer(keys, 1);
        var two = new com.ebenyra.playeraccount.adapter.out.crypto.AesSealer(keys, 2);

        assertThat(one.fingerprint("1990-01-01"))
                .startsWith("v1:")
                .isEqualTo(one.fingerprint("1990-01-01"))
                .doesNotContain(com.ebenyra.common.domain.identity.Digests.sha256Hex("1990-01-01"));
        assertThat(two.fingerprint("1990-01-01").substring(3))
                .isNotEqualTo(one.fingerprint("1990-01-01").substring(3));

        var group = PlayerStack.group();
        var player = stack.join(group);
        var support = support(group, group.a());
        Map<String, Object> request = body("fields", Map.of("profile.birthDate", "1990-01-01"));
        String path = "/" + player.account() + "/profile";
        ok(stack.post(support, path, request));
        ok(stack.post(support, path, request));
        var changed = new java.util.LinkedHashMap<>(request);
        changed.put("fields", Map.of("profile.birthDate", "1990-01-02"));
        refused(stack.post(support, path, changed), 409, "IDEMPOTENCY_CONFLICT");
    }

    private void closeByStaff(PlayerStack.Group group, PlayerStack.Actor player) {
        var closing = accepted(stack.post(
                releaser(group, player.book()),
                "/" + player.account() + "/closure",
                body("closedBy", "BY_STAFF", "reasonCode", "SYNTHETIC_REASON")));
        ok(stack.decide(releaser(group, player.book()), closing, "closure", true));
    }

    private static PlayerStack.Actor protector(PlayerStack.Group group, UUID book) {
        return staff(group.tenant(), book, "players:read", "players:close", "players:restrict.protective");
    }

    /** C4 clarification 11: a suspended player asks, staff decide, and the closure stays the player's. */
    @Test
    void aSuspendedPlayerAsksToCloseAndTheClosureStaysThePlayers() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        var one = releaser(group, group.a());
        var two = releaser(group, group.a());
        restrict(support(group, group.a()), player, "/suspension", "COMMERCIAL");

        var agent = accepted(stack.post(one, "/" + player.account() + "/agent", body("agentRef", "agent-7")));
        ok(stack.decide(two, agent, "agent", true));
        var asked = ok(stack.post(player, "/me/closure", body("reasonCode", "NO_LONGER_WANTED")));
        assertThat(asked.text("closure")).isEqualTo("REQUESTED");
        assertThat(state(player)).isEqualTo("SUSPENDED");
        refused(
                stack.post(
                        one,
                        "/" + player.account() + "/closure",
                        body("closedBy", "PROTECTIVE", "reasonCode", "SYNTHETIC_REASON")),
                403,
                "FORBIDDEN");
        var closing = accepted(stack.post(
                one,
                "/" + player.account() + "/closure",
                body("closedBy", "BY_STAFF", "reasonCode", "SYNTHETIC_REASON")));
        ok(stack.decide(two, closing, "closure", true));

        assertThat(value("SELECT closed_by FROM player_account WHERE id = ?", player.account()))
                .isEqualTo("BY_PLAYER");
        assertThat(ok(stack.get(one, "/" + player.account())).text("agentRef")).isEqualTo("agent-7");
        refused(stack.post(one, "/" + player.account() + "/agent", body("agentRef", "agent-8")), 409, "ALREADY_CLOSED");
    }

    /** A-PLY-16: one command for each account of the identity, a failure is visible, a new account opens restricted. */
    @Test
    void aCaseRestrictsEveryAccountOfTheIdentityOneByOne() {
        var group = PlayerStack.group();
        UUID subject = UUID.randomUUID();
        var inA = stack.join(group, group.a(), subject);
        var inB = stack.join(group, group.b(), subject);
        var officer = officer(group);
        UUID caseId = ok(stack.post(
                        officer, "/cases", body("accountId", inA.account(), "reasonCode", "SYNTHETIC_CONCERN")))
                .id("caseId");
        assertThat(states(officer, caseId)).containsOnly("PENDING");
        assertThat(List.of(state(inA), state(inB))).containsOnly("OPEN");

        restrictInCase(officer, caseId, inA);
        String path = "/cases/" + caseId + "/accounts/" + inB.account() + "/restriction";
        try (var held = new PlayerStack.Held(
                "SELECT 1 FROM player_account WHERE id = '" + inB.account() + "' FOR NO KEY UPDATE")) {
            var failed = stack.post(
                    officer, path, body("restrictionClass", "PROTECTIVE", "reasonCode", "SYNTHETIC_CONCERN"));
            assertThat(failed.status()).isGreaterThanOrEqualTo(400);
        }
        assertThat(states(officer, caseId)).containsExactlyInAnyOrder("RESTRICTED", "FAILED");
        assertThat(state(inB)).isEqualTo("OPEN");

        restrictInCase(officer, caseId, inB);
        assertThat(states(officer, caseId)).containsOnly("RESTRICTED");
        var inC = stack.join(group, group.c(), subject);
        assertThat(state(inC)).isEqualTo("RESTRICTED");
        assertThat(states(officer, caseId)).hasSize(3).containsOnly("RESTRICTED");
        var others = ok(stack.get(officer, "/" + inA.account() + "/other-accounts"))
                .body()
                .path("accounts");
        assertThat(others.size()).isEqualTo(2);
        refused(stack.get(support(group, group.a()), "/" + inA.account() + "/other-accounts"), 403, "FORBIDDEN");
    }

    private void restrictInCase(PlayerStack.Actor officer, UUID caseId, PlayerStack.Actor player) {
        ok(stack.post(
                officer,
                "/cases/" + caseId + "/accounts/" + player.account() + "/restriction",
                body("restrictionClass", "PROTECTIVE", "reasonCode", "SYNTHETIC_CONCERN")));
    }

    private List<String> states(PlayerStack.Actor officer, UUID caseId) {
        return ok(stack.get(officer, "/cases/" + caseId))
                .body()
                .path("accounts")
                .valueStream()
                .map(account -> account.path("state").asString())
                .toList();
    }

    /** A-PLY-12: bounded, masked, revealed with a reason, limited and audited, and nothing of one book in another. */
    @Test
    void staffSearchMaskedAndEveryRevealIsLimitedAndAudited() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        var support = support(group, group.a());
        String email = "someone-" + UUID.randomUUID() + "@synthetic.test";
        ok(stack.post(
                support,
                "/" + player.account() + "/profile",
                body("fields", Map.of("contact.email", email, "profile.givenName", "Synthetic"))));

        JsonNode view = ok(stack.get(support, "/" + player.account())).body();
        assertThat(view.path("private").path("contact.email").asString()).isEqualTo("s***@synthetic.test");
        assertThat(view.path("private").path("profile.givenName").asString()).isEqualTo("S***");
        assertThat(view.toString()).doesNotContain(email);
        JsonNode found = ok(stack.get(support, "?limit=50")).body();
        assertThat(found.path("accounts").size()).isOne();
        assertThat(found.toString()).doesNotContain(email);
        refused(stack.get(support, "?limit=51"), 400, "INVALID_REQUEST");
        refused(stack.get(officer(group), ""), 403, "FORBIDDEN");

        String path = "/" + player.account() + "/reveal";
        refused(stack.post(support, path, body("field", "contact.email", "reason", " ")), 400, "REASON_REQUIRED");
        for (int i = 0; i < 3; i++) {
            assertThat(ok(stack.post(support, path, body("field", "contact.email")))
                            .text("value"))
                    .isEqualTo(email);
        }
        refused(stack.post(support, path, body("field", "contact.email")), 409, "REVEAL_LIMIT");
        assertThat(count("SELECT count(*) FROM private_read WHERE account_id = ?", player.account()))
                .isEqualTo(3);
        assertThat(count(
                        "SELECT count(*) FROM audit_record WHERE operation = 'account.reveal' AND actor = ?",
                        support.name()))
                .isEqualTo(3);
        for (String table : List.of("audit_record", "command_receipt", "outbox_event", "private_read", "profile")) {
            assertThat(count("SELECT count(*) FROM " + table + " t WHERE t::text LIKE ?", "%" + email + "%"))
                    .as(table)
                    .isZero();
        }

        var ofB = support(group, group.b());
        refused(stack.get(ofB, "/" + player.account()), 404, "NOT_FOUND");
        refused(stack.post(ofB, path, body("field", "contact.email")), 404, "NOT_FOUND");
        assertThat(ok(stack.get(ofB, "")).body().path("accounts").size()).isZero();
    }

    /** A-PLY-15, the part of S03: joining follows the book, and the account only takes away. */
    @Test
    void joiningFollowsTheStateOfTheBookAndItsPolicy() {
        var group = PlayerStack.group();
        var player = PlayerStack.player(group.tenant(), group.a(), UUID.randomUUID());
        for (String bookState : List.of("DRAFT", "SUSPENDED", "CLOSING", "CLOSED")) {
            PlayerStack.publish(group.tenant(), group.realm(), group.a(), bookState, "true");
            refused(
                    stack.post(player, "/me", body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)),
                    409,
                    "REGISTRATION_NOT_ALLOWED");
        }
        PlayerStack.publish(group.tenant(), group.realm(), group.a(), "ACTIVE", "false");
        refused(
                stack.post(player, "/me", body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)),
                409,
                "REGISTRATION_NOT_ALLOWED");
        PlayerStack.publish(group.tenant(), group.realm(), group.a(), "ACTIVE", "true");
        PlayerStack.PEERS.tenancyDown = true;
        refused(
                stack.post(player, "/me", body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)),
                503,
                "UNAVAILABLE");
        PlayerStack.PEERS.tenancyDown = false;
        refused(
                stack.post(player, "/me", body("acceptTerms", true, "termsVersion", "other")),
                400,
                "TERMS_NOT_ACCEPTED");
        assertThat(count("SELECT count(*) FROM player_account WHERE subject_id = ?", player.subject()))
                .isZero();

        var joined = stack.join(group, group.a(), player.subject());
        ok(stack.post(joined, "/me/preferences", body("preferences", Map.of("locale", "es-AR"))));
        assertThat(ok(stack.get(joined, "/me/preferences")).text("locale")).isEqualTo("es-AR");
        ok(stack.post(joined, "/me/closure", body("reasonCode", "NO_LONGER_WANTED")));
        refused(
                stack.post(joined, "/me/preferences", body("preferences", Map.of("locale", "en-GB"))),
                409,
                "ALREADY_CLOSED");
    }

    /** A-PLY-14 (ADR-027): a fixed number of statements, versions that only advance, and indexed reads. */
    @Test
    void theOrmReadsInAFixedNumberOfStatementsAndOverItsIndexes() {
        var group = PlayerStack.group();
        var support = support(group, group.a());
        var player = stack.join(group);
        var one = PlayerStack.statements(() -> ok(stack.get(support, "")));
        for (int i = 0; i < 9; i++) {
            stack.join(group);
        }
        var ten = PlayerStack.statements(() -> ok(stack.get(support, "")));
        assertThat(ten).hasSize(one.size());
        var me = PlayerStack.statements(() -> ok(stack.get(player, "/me")));
        assertThat(me.size()).isLessThanOrEqualTo(12);
        LOG.warn("S03 statements: search {}, own account {}", ten.size(), me.size());

        long version = count("SELECT version FROM player_account WHERE id = ?", player.account());
        restrict(support, player, "/restrictions", "COMMERCIAL", "WAGER");
        restrict(support, player, "/restrictions", "COMMERCIAL", "DEPOSIT");
        assertThat(count("SELECT version FROM player_account WHERE id = ?", player.account()))
                .isEqualTo(version + 2);

        for (String query : Set.of(
                "SELECT * FROM player_account WHERE tenant_id = '" + group.tenant() + "' AND book_id = '" + group.a()
                        + "' AND subject_id = '" + player.subject() + "'",
                "SELECT * FROM player_account WHERE tenant_id = '" + group.tenant() + "' AND book_id = '" + group.a()
                        + "' AND number > 0 ORDER BY number LIMIT 20")) {
            assertThat(plan(query)).contains("Index");
        }
    }

    private static String plan(String query) {
        try (var connection = PlayerStack.connect("owner");
                var statement = connection.createStatement()) {
            statement.execute("SET enable_seqscan = off");
            var plan = new StringBuilder();
            try (var rows = statement.executeQuery("EXPLAIN " + query)) {
                while (rows.next()) {
                    plan.append(rows.getString(1)).append('\n');
                }
            }
            LOG.warn("S03 query plan: {}", plan);
            return plan.toString();
        } catch (SQLException e) {
            throw new IllegalStateException(query, e);
        }
    }
}
