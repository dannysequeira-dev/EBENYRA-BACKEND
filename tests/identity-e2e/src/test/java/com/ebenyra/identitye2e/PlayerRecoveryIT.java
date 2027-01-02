package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.PlayerStack.accepted;
import static com.ebenyra.identitye2e.PlayerStack.body;
import static com.ebenyra.identitye2e.PlayerStack.count;
import static com.ebenyra.identitye2e.PlayerStack.ok;
import static com.ebenyra.identitye2e.PlayerStack.refused;
import static com.ebenyra.identitye2e.PlayerStack.staff;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The witness of S02, the security epoch, the recovery hold and the gap in numbers (A-REC-04, 07, 08, 10). */
class PlayerRecoveryIT {

    private final PlayerStack stack = PlayerStack.shared();

    private static void awaitState(PlayerStack stack, PlayerStack.Actor player, int status) {
        for (int i = 0; i < 40 && stack.get(player, "/me").status() != status; i++) {
            IdentityStack.pause(100);
        }
    }

    /** A-REC-07: a history of S02 that differs refuses everything; silence raises nothing. */
    @Test
    void aDifferingHistoryOfIdentityClosesTheAccountsUntilADeclaredRecovery() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        long epoch = count("SELECT coalesce(max(epoch), 0) FROM identity_witness") + 1;
        UUID subject = player.subject();
        try {
            PlayerStack.PEERS.chain = chain(epoch, 5, "a");
            PlayerStack.PEERS.facts = "{\"epoch\":" + epoch
                    + ",\"nextAfter\":900000007,\"facts\":[{\"position\":900000007,"
                    + "\"subjectId\":\"" + subject + "\",\"type\":\"SubjectLocked\","
                    + "\"occurredAt\":\"2027-01-02T00:00:00Z\"}]}";
            for (int i = 0; i < 40 && count("SELECT facts_position FROM identity_witness") != 900000007; i++) {
                IdentityStack.pause(100);
            }
            assertThat(count("SELECT number FROM identity_witness")).isEqualTo(5);

            PlayerStack.PEERS.identityDown = true;
            IdentityStack.pause(700);
            ok(stack.get(player, "/me"));
            PlayerStack.PEERS.identityDown = false;

            PlayerStack.PEERS.chain = chain(epoch, 5, "b");
            awaitState(stack, player, 503);
            refused(stack.get(player, "/me"), 503, "IDENTITY_HISTORY_ALARM");
            refused(stack.post(player, "/me/protection", body()), 503, "IDENTITY_HISTORY_ALARM");
            var copy = ok(PlayerStack.workload(stack.service, PlayerStack.S02, "GET", "/subject-security", null))
                    .body();
            assertThat(copy.path("witness").path("alarm").asBoolean()).isTrue();
            assertThat(copy.path("witness").path("factsPosition").asLong()).isEqualTo(900000007);
            assertThat(copy.toString()).contains(subject.toString(), "SubjectLocked");

            PlayerStack.PEERS.chain = chain(epoch + 1, 0, "");
            awaitState(stack, player, 200);
            ok(stack.get(player, "/me"));
        } finally {
            PlayerStack.PEERS.identityDown = false;
            PlayerStack.PEERS.chain = chain(1, 0, "");
            PlayerStack.PEERS.facts = "{\"epoch\":1,\"nextAfter\":0,\"facts\":[]}";
            PlayerStack.asOwner("UPDATE identity_witness SET epoch = 0, number = 0, digest = '', strikes = 0, "
                    + "flagged_at = NULL, facts_epoch = 0, facts_position = 0");
        }
    }

    private static String chain(long epoch, long number, String digest) {
        return "{\"epoch\":" + epoch + ",\"number\":" + number + ",\"digest\":\"" + digest + "\",\"digestAt\":\""
                + digest + "\"}";
    }

    /**
     * A-REC-04 and A-REC-10: after a restore the accounts are on hold, what was restricted after the backup is missing
     * and shown as unknown, no number is given twice, and the release needs two people.
     */
    @Test
    void aNewEpochHoldsEveryAccountAndGivesNoNumberTwice() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        var support = staff(group.tenant(), group.a(), "players:restrict", "players:restrict.commercial");
        ok(stack.post(
                support,
                "/" + player.account() + "/restrictions",
                body(
                        "restrictionClass",
                        "COMMERCIAL",
                        "operations",
                        java.util.List.of("WAGER"),
                        "reasonCode",
                        "SYNTHETIC_REASON")));
        long before = count("SELECT number FROM player_account WHERE id = ?", player.account());
        long epoch = count("SELECT epoch FROM security_epoch");

        // What a restore of an earlier backup does, and the raise of the procedure: the restriction is not there.
        PlayerStack.asOwner(
                "ALTER TABLE account_restriction DISABLE TRIGGER account_restriction_keep",
                "DELETE FROM account_restriction WHERE account_id = '" + player.account() + "'",
                "ALTER TABLE account_restriction ENABLE TRIGGER account_restriction_keep",
                "UPDATE security_epoch SET epoch = " + (epoch + 1));

        var view = ok(stack.get(player, "/me")).body();
        assertThat(view.path("recoveryHold").asBoolean()).isTrue();
        assertThat(view.path("protectionUnknown").asBoolean()).isTrue();
        assertThat(view.path("restrictions").size()).isZero();
        refused(
                stack.post(player, "/me/preferences", body("preferences", Map.of("locale", "es-AR"))),
                409,
                "RECOVERY_HOLD");
        var eligibility = ok(PlayerStack.workload(
                stack.service,
                PlayerStack.ELIGIBILITY,
                "POST",
                "/" + player.account() + "/eligibility",
                Map.of("tenantId", group.tenant(), "bookId", group.a(), "operation", "WAGER")));
        assertThat(eligibility.text("outcome")).isNotEqualTo("PERMITTED");
        assertThat(eligibility.body().path("checks").get(0).path("code").asString())
                .isEqualTo("PROTECTION_UNKNOWN");

        var later = stack.join(group);
        assertThat(count("SELECT number FROM player_account WHERE id = ?", later.account()))
                .isGreaterThan(before + 500_000);

        var one = staff(group.tenant(), group.a(), "players:recovery.release");
        var two = staff(group.tenant(), group.a(), "players:recovery.release");
        var release = accepted(stack.post(one, "/recovery-releases", body()));
        refused(stack.decide(one, release, "recovery-release", true), 409, "SAME_PRINCIPAL");
        ok(stack.decide(two, release, "recovery-release", true));

        var released = ok(stack.get(player, "/me")).body();
        assertThat(released.path("recoveryHold").asBoolean()).isFalse();
        assertThat(released.path("protectionUnknown").asBoolean()).isTrue();
        ok(stack.post(player, "/me/preferences", body("preferences", Map.of("locale", "es-AR"))));

        // Joining again, in the same book or in another, and joining for the first time: none of them is known to be
        // free of a protection that the restore may have lost.
        ok(stack.post(player, "/me", body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)));
        var elsewhere = stack.join(group, group.b(), player.subject());
        for (var joined : java.util.List.of(player, elsewhere, later, stack.join(group))) {
            assertThat(ok(stack.get(joined, "/me"))
                            .body()
                            .path("protectionUnknown")
                            .asBoolean())
                    .isTrue();
            var answer = ok(PlayerStack.workload(
                    stack.service,
                    PlayerStack.ELIGIBILITY,
                    "POST",
                    "/" + joined.account() + "/eligibility",
                    Map.of("tenantId", group.tenant(), "bookId", joined.book(), "operation", "WAGER")));
            assertThat(answer.body().path("checks").get(0).path("code").asString())
                    .isEqualTo("PROTECTION_UNKNOWN");
        }
    }

    /** A-REC-08: a floor above the stored epoch keeps the service closed, and without a floor it does not start. */
    @Test
    void withoutItsFloorTheServiceStaysClosed() {
        var group = PlayerStack.group();
        var player = PlayerStack.player(group.tenant(), group.a(), UUID.randomUUID());
        long epoch = count("SELECT epoch FROM security_epoch");
        try (var closed = PlayerStack.start(epoch + 1)) {
            refused(
                    PlayerStack.send(
                            closed,
                            player,
                            "POST",
                            "/me",
                            body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)),
                    503,
                    "CLOSED_MODE");
        }
        assertThatThrownBy(() ->
                        PlayerStack.start(1, "--EBENYRA_SECURITY_EPOCH_FLOOR=0").close())
                .hasStackTraceContaining("security-epoch-floor");
        assertThatThrownBy(() -> PlayerStack.as("app", "UPDATE security_epoch SET epoch = 99"))
                .hasMessageContaining("permission denied");
    }
}
