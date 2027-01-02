package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.PlayerStack.body;
import static com.ebenyra.identitye2e.PlayerStack.ok;
import static com.ebenyra.identitye2e.PlayerStack.refused;
import static com.ebenyra.identitye2e.PlayerStack.staff;
import static com.ebenyra.identitye2e.PlayerStack.value;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.playeraccount.domain.Eligibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** Eligibility with a synthetic authority that is a process of its own, and self-protection (A-PLY-08, 09). */
// The held lock is the barrier: it is closed and never read.
@SuppressWarnings("try")
class PlayerEligibilityIT {

    private final PlayerStack stack = PlayerStack.shared();

    /** A-PLY-09: every combination; the first outcome in the order wins. */
    @Test
    void theFirstOutcomeOfTheOrderWins() {
        var outcomes = Eligibility.Outcome.values();
        int combinations = 0;
        for (int number = 0; number < Math.pow(outcomes.length, 4); number++) {
            List<Eligibility.Check> checks = new ArrayList<>();
            int rest = number;
            for (String authority : List.of("S03", "S04", "S05", "S18")) {
                checks.add(new Eligibility.Check(authority, outcomes[rest % outcomes.length], null, null, null));
                rest /= outcomes.length;
            }
            var expected = checks.stream()
                    .mapToInt(check -> check.outcome().ordinal())
                    .min()
                    .orElseThrow();
            assertThat(Eligibility.combine(checks)).isEqualTo(outcomes[expected]);
            combinations++;
        }
        assertThat(combinations).isEqualTo(625);
        assertThat(Eligibility.combine(List.of())).isEqualTo(Eligibility.Outcome.UNAVAILABLE);
    }

    private PlayerStack.Response eligibility(PlayerStack.Group group, PlayerStack.Actor player, String operation) {
        return eligibility(stack.service, group, player, operation);
    }

    private static PlayerStack.Response eligibility(
            org.springframework.context.ConfigurableApplicationContext app,
            PlayerStack.Group group,
            PlayerStack.Actor player,
            String operation) {
        return PlayerStack.workload(
                app,
                PlayerStack.ELIGIBILITY,
                "POST",
                "/" + player.account() + "/eligibility",
                Map.of("tenantId", group.tenant(), "bookId", player.book(), "operation", operation));
    }

    private static Map<String, String> outcomes(PlayerStack.Response answer) {
        return ok(answer)
                .body()
                .path("checks")
                .valueStream()
                .collect(java.util.stream.Collectors.toMap(
                        check -> check.path("authority").asString(),
                        check -> check.path("outcome").asString()));
    }

    /** The mark of a restore comes before a missing authority in the order of outcomes. */
    private static String undecided() {
        return "UNKNOWN".equals(PlayerStack.unrestricted()) ? "UNKNOWN" : "UNAVAILABLE";
    }

    /** A-PLY-09: without S04, S05 and S18 no setting makes an operation permitted. */
    @Test
    void noProfileWithoutTheAuthoritiesEverPermits() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        assertThat(PlayerStack.Authority.shared().pid())
                .isNotEqualTo(ProcessHandle.current().pid());
        for (String operation : List.of("WAGER", "DEPOSIT", "WITHDRAW", "CASINO", "PROMOTION")) {
            var answer = ok(eligibility(group, player, operation));
            assertThat(answer.text("outcome")).isEqualTo(undecided());
            assertThat(outcomes(answer))
                    .containsEntry("S03", PlayerStack.unrestricted())
                    .containsEntry("S05", "UNAVAILABLE")
                    .containsEntry("S04", "UNAVAILABLE");
        }
        String url = PlayerStack.Authority.shared().url;
        try (var all =
                PlayerStack.start(1, "--EBENYRA_ELIGIBILITY_S04_URL=" + url, "--EBENYRA_ELIGIBILITY_S18_URL=" + url)) {
            var answer = eligibility(all, group, player, "WAGER");
            assertThat(ok(answer).text("outcome")).isEqualTo(undecided());
            assertThat(outcomes(answer).values()).containsOnly(PlayerStack.unrestricted(), "UNAVAILABLE");
            assertThat(outcomes(answer)).containsEntry("S04", "UNAVAILABLE").containsEntry("S18", "UNAVAILABLE");
        }
    }

    /** A denial to wager never traps funds: a withdrawal is denied only by a restriction that names it. */
    @Test
    void eachOperationIsAnsweredApart() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        var support = staff(group.tenant(), group.a(), "players:restrict", "players:restrict.commercial");
        ok(stack.post(
                support,
                "/" + player.account() + "/suspension",
                body("restrictionClass", "COMMERCIAL", "reasonCode", "SYNTHETIC_REASON")));

        assertThat(ok(eligibility(group, player, "WAGER")).text("outcome")).isEqualTo("DENIED");
        assertThat(outcomes(eligibility(group, player, "WITHDRAW"))).containsEntry("S03", PlayerStack.unrestricted());
        ok(stack.post(
                support,
                "/" + player.account() + "/restrictions",
                body(
                        "restrictionClass",
                        "COMMERCIAL",
                        "operations",
                        List.of("WITHDRAW"),
                        "reasonCode",
                        "SYNTHETIC_REASON")));
        assertThat(ok(eligibility(group, player, "WITHDRAW")).text("outcome")).isEqualTo("DENIED");
        refused(
                PlayerStack.workload(
                        stack.service,
                        PlayerStack.ELIGIBILITY,
                        "POST",
                        "/" + player.account() + "/eligibility",
                        Map.of("tenantId", UUID.randomUUID(), "bookId", group.a(), "operation", "WAGER")),
                403,
                "FORBIDDEN");
    }

    /**
     * A-PLY-08: a protection on the subject applies in a new account of another book; self-protection restricts at once,
     * and an account that is opened at the same time or later is restricted. Nobody can decline the request.
     */
    @Test
    void aProtectionOfTheSubjectReachesEveryNewAccount() {
        var group = PlayerStack.group();
        UUID subject = UUID.randomUUID();
        var inA = stack.join(group, group.a(), subject);
        var bystander = PlayerStack.player(group.tenant(), group.b(), subject);

        CompletableFuture<PlayerStack.Response> protection;
        CompletableFuture<PlayerStack.Response> joining;
        try (var held =
                new PlayerStack.Held("SELECT 1 FROM subject_guard WHERE subject_id = '" + subject + "' FOR UPDATE")) {
            protection = CompletableFuture.supplyAsync(() -> stack.post(inA, "/me/protection", body()));
            PlayerStack.awaitBlocked(1);
            joining = CompletableFuture.supplyAsync(
                    () -> stack.post(bystander, "/me", body("acceptTerms", true, "termsVersion", PlayerStack.TERMS)));
            PlayerStack.awaitBlocked(2);
        }
        assertThat(ok(protection.join()).text("covers")).isEqualTo("THIS_ACCOUNT_ONLY");
        assertThat(ok(joining.join()).text("state")).isEqualTo("RESTRICTED");
        var later = stack.join(group, group.c(), subject);
        assertThat(value("SELECT state FROM player_account WHERE id = ?", later.account()))
                .isEqualTo("RESTRICTED");
        assertThat(ok(eligibility(group, later, "WAGER")).text("outcome")).isEqualTo("DENIED");

        var officer = staff(group.tenant(), null, "players:case.open");
        var requests = ok(stack.get(officer, "/protective-requests")).body().path("requests");
        assertThat(requests.size()).isOne();
        assertThat(metric("ebenyra_players_protective_requests_open")).isTrue();

        var elsewhere = stack.join(group, group.a(), UUID.randomUUID());
        PlayerStack.Authority.shared().protect(elsewhere.subject());
        var second = stack.join(group, group.b(), elsewhere.subject());
        assertThat(outcomes(eligibility(group, second, "WAGER"))).containsEntry("S05", "DENIED");
    }

    private boolean metric(String name) {
        for (int i = 0; i < 20; i++) {
            boolean raised = TenancyStack.management(stack.service, "/actuator/prometheus")
                    .lines()
                    .anyMatch(line -> line.startsWith(name) && !line.endsWith(" 0.0"));
            if (raised) {
                return true;
            }
            IdentityStack.pause(200);
        }
        return false;
    }
}
