package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.PlayerStack.accepted;
import static com.ebenyra.identitye2e.PlayerStack.body;
import static com.ebenyra.identitye2e.PlayerStack.ok;
import static com.ebenyra.identitye2e.PlayerStack.refused;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.playeraccount.config.HumanRoutes;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Every route of S03 against another tenant, another book and a wrong credential (A-ORG-02, 03, A-MCH-03, 06). */
class PlayerRoutesIT {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PlayerRoutesIT.class);

    /** What a workload calls, and the permission that it takes. */
    private static final Set<String> WORKLOAD_ROUTES = Set.of(
            "GET /internal/v1/player-accounts/lookup",
            "POST /internal/v1/player-accounts/{id}/eligibility",
            "GET /internal/v1/player-accounts/facts",
            "GET /internal/v1/player-accounts/subject-security",
            "POST /internal/v1/player-accounts/witness/clearing");

    private static final Set<String> STAFF = Set.of(
            "players:read",
            "players:cross-book.read",
            "players:reveal",
            "players:profile.write",
            "players:restrict",
            "players:restrict.commercial",
            "players:restrict.compliance",
            "players:restrict.protective",
            "players:case.open",
            "players:release",
            "players:close",
            "players:agent.assign",
            "players:recovery.release");

    private final PlayerStack stack = PlayerStack.shared();

    @Test
    void everyHandlerIsADeclaredRouteOfAPersonOrARouteOfAWorkload() {
        Set<String> handlers = stack
                .service
                .getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                .getHandlerMethods()
                .keySet()
                .stream()
                .flatMap(mapping -> mapping.getMethodsCondition().getMethods().stream()
                        .flatMap(method -> mapping.getPathPatternsCondition().getPatternValues().stream()
                                .map(path -> method + " " + path)))
                .filter(route -> route.contains(PlayerStack.API))
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> declared = new TreeSet<>(WORKLOAD_ROUTES);
        HumanRoutes.all().forEach(route -> declared.add(route.method() + " " + route.path()));

        assertThat(handlers).containsExactlyElementsOf(declared);
    }

    /** What exists in one book, which nobody of another book or tenant reaches. */
    private record Existing(UUID account, UUID caseId, UUID change) {}

    private Existing existing(PlayerStack.Group group) {
        var player = stack.join(group);
        var officer = PlayerStack.staff(group.tenant(), null, "players:case.open");
        var closer = PlayerStack.staff(group.tenant(), group.a(), "players:close");
        UUID caseId = ok(stack.post(
                        officer, "/cases", body("accountId", player.account(), "reasonCode", "SYNTHETIC_CONCERN")))
                .id("caseId");
        UUID change = accepted(stack.post(
                        closer,
                        "/" + player.account() + "/closure",
                        body("closedBy", "BY_STAFF", "reasonCode", "SYNTHETIC_REASON")))
                .id("changeId");
        return new Existing(player.account(), caseId, change);
    }

    private static String path(DelegatedRoute route, Existing of) {
        return route.path()
                .substring(PlayerStack.API.length())
                .replace("{caseId}", of.caseId().toString())
                .replace("{accountId}", of.account().toString())
                .replace(
                        "{id}",
                        route.path().contains("-changes/") || route.path().contains("/changes/")
                                ? of.change().toString()
                                : of.account().toString());
    }

    /** A well-formed body of each changing route, naming what exists. */
    private static Map<String, Object> request(DelegatedRoute route, Existing of) {
        Object[] fields = switch (route.operation().substring("s03.".length())) {
            case "account.preferences" -> new Object[] {"preferences", Map.of("locale", "es-AR")};
            case "account.protect", "account.reopen", "recovery.release" -> new Object[] {};
            case "account.close" -> new Object[] {"reasonCode", "SYNTHETIC_REASON"};
            case "case.open" -> new Object[] {"accountId", of.account(), "reasonCode", "SYNTHETIC_REASON"};
            case "case.restrict" -> new Object[] {"restrictionClass", "PROTECTIVE", "reasonCode", "SYNTHETIC_REASON"};
            case "account.reveal" -> new Object[] {"field", "contact.email"};
            case "account.profile" -> new Object[] {"fields", Map.of("contact.email", "x@synthetic.test")};
            case "account.restrict", "account.suspend" ->
                new Object[] {
                    "restrictionClass", "PROTECTIVE", "operations", List.of("ALL"), "reasonCode", "SYNTHETIC_REASON"
                };
            case "account.lift" -> new Object[] {"restrictionId", UUID.randomUUID()};
            case "account.staff-close" -> new Object[] {"closedBy", "BY_STAFF", "reasonCode", "SYNTHETIC_REASON"};
            case "account.agent" -> new Object[] {"agentRef", "agent-1"};
            default -> new Object[] {"digest", "0".repeat(64), "approve", false};
        };
        return body(fields);
    }

    /** A-ORG-02 and A-ORG-03: the identifiers of one book give nothing in another book or tenant. */
    @Test
    void anotherBookAndAnotherTenantReachNothing() {
        var group = PlayerStack.group();
        var other = PlayerStack.group();
        Existing of = existing(group);
        var sameTenant =
                new PlayerStack.Actor("STAFF", UUID.randomUUID().toString(), STAFF, group.tenant(), group.b(), null);
        var otherTenant =
                new PlayerStack.Actor("STAFF", UUID.randomUUID().toString(), STAFF, other.tenant(), other.a(), null);
        var otherOfficer =
                new PlayerStack.Actor("STAFF", UUID.randomUUID().toString(), STAFF, other.tenant(), null, null);
        var playerElsewhere =
                PlayerStack.player(other.tenant(), other.a(), UUID.randomUUID()).with(of.account());
        var playerInB =
                PlayerStack.player(group.tenant(), group.b(), UUID.randomUUID()).with(of.account());
        String before = rows(of);
        List<String> results = new ArrayList<>();

        for (DelegatedRoute route : HumanRoutes.all()) {
            boolean own = route.path().startsWith(PlayerStack.API + "/me");
            // A list and a release carry no identifier: they are of the scope of the context alone.
            if (route.path().equals(PlayerStack.API)
                    || route.path().endsWith("/protective-requests")
                    || route.path().endsWith("/recovery-releases")
                    || "s03.account.join".equals(route.operation())) {
                continue;
            }
            for (var actor :
                    own ? List.of(playerElsewhere, playerInB) : List.of(sameTenant, otherTenant, otherOfficer)) {
                var answer = PlayerStack.send(
                        stack.service,
                        actor,
                        route.method(),
                        path(route, of),
                        route.operation() == null ? null : request(route, of));
                results.add(route.method() + " " + route.path() + " " + answer.status() + " " + answer.code());
                assertThat(answer.status())
                        .as("%s %s %s", route.method(), route.path(), answer.body())
                        .isIn(403, 404);
            }
        }
        assertThat(rows(of)).isEqualTo(before);
        assertThat(ok(stack.get(sameTenant, "")).body().path("accounts").size()).isZero();
        assertThat(ok(stack.get(otherTenant, "")).body().path("accounts").size())
                .isZero();
        assertThat(ok(stack.get(otherOfficer, "/protective-requests"))
                        .body()
                        .path("requests")
                        .size())
                .isZero();
        LOG.warn("Refusals of other books and tenants:\n{}", String.join("\n", results));
    }

    private static String rows(Existing of) {
        return PlayerStack.value(
                "SELECT state || ' ' || version || ' ' "
                        + "|| (SELECT count(*) FROM account_restriction WHERE account_id = a.id) || ' ' "
                        + "|| (SELECT count(*) FROM preference WHERE account_id = a.id) || ' ' "
                        + "|| (SELECT count(*) FROM private_read WHERE account_id = a.id) || ' ' "
                        + "|| (SELECT state FROM change_request WHERE id = ?) "
                        + "FROM player_account a WHERE id = ?",
                of.change(),
                of.account());
    }

    /** A-MCH-03 and A-MCH-06: credential, context and audience are each needed, and the ceiling holds. */
    @Test
    void aContextWorksOnlyWithItsCallerItsAudienceAndWithinTheCeiling() {
        var group = PlayerStack.group();
        var player = stack.join(group);
        URI me = URI.create(TenancyStack.url(stack.service) + PlayerStack.API + "/me");
        byte[] nothing = new byte[0];
        String context = PlayerStack.context(player, "player-account", "GET", me, nothing);

        ok(PlayerStack.exchange(me, "GET", nothing, Persons.GATEWAY, context));
        assertThat(PlayerStack.exchange(me, "GET", nothing, Persons.GATEWAY, null)
                        .status())
                .isEqualTo(401);
        assertThat(PlayerStack.exchange(me, "GET", nothing, null, context).status())
                .isEqualTo(401);
        assertThat(PlayerStack.exchange(me, "GET", nothing, PlayerStack.S02, context)
                        .status())
                .isEqualTo(401);
        for (String audience : List.of("tenancy-policy", "identity", "experience-query", "wallet")) {
            String foreign = PlayerStack.context(player, audience, "GET", me, nothing);
            assertThat(PlayerStack.exchange(me, "GET", nothing, Persons.GATEWAY, foreign)
                            .status())
                    .as(audience)
                    .isEqualTo(401);
        }
        var beyond = new PlayerStack.Actor(
                "PLAYER", player.name(), Set.of("players:facts.read"), group.tenant(), group.a(), player.account());
        refused(stack.get(beyond, "/me"), 403, "FORBIDDEN");
        refused(stack.get(beyond, "/facts"), 403, "FORBIDDEN");

        // A changed body no longer matches what was signed.
        URI closure = URI.create(me + "/closure");
        byte[] signed = TenancyStack.JSON
                .writeValueAsString(body("reasonCode", "NO_LONGER_WANTED"))
                .getBytes(StandardCharsets.UTF_8);
        byte[] sent = TenancyStack.JSON
                .writeValueAsString(body("reasonCode", "SOMETHING_ELSE"))
                .getBytes(StandardCharsets.UTF_8);
        String bound = PlayerStack.context(player, "player-account", "POST", closure, signed);
        assertThat(PlayerStack.exchange(closure, "POST", sent, Persons.GATEWAY, bound)
                        .status())
                .isEqualTo(401);

        for (String route : List.of(
                "/lookup?tenantId=" + group.tenant() + "&bookId=" + group.a() + "&subjectId=" + player.subject(),
                "/facts",
                "/subject-security")) {
            assertThat(PlayerStack.workload(stack.service, PlayerStack.ELIGIBILITY, "GET", route, null)
                            .status())
                    .as(route)
                    .isEqualTo(403);
        }
        var lookup = ok(PlayerStack.workload(
                stack.service,
                PlayerStack.S02,
                "GET",
                "/lookup?tenantId=" + group.tenant() + "&bookId=" + group.a() + "&subjectId=" + player.subject(),
                null));
        assertThat(lookup.text("accountId")).isEqualTo(player.account().toString());
        var facts = ok(PlayerStack.workload(stack.service, PlayerStack.FACTS, "GET", "/facts", null));
        assertThat(facts.body().path("facts").size()).isPositive();
        refused(
                PlayerStack.workload(stack.service, PlayerStack.FACTS, "GET", "/facts?epoch=999&after=1", null),
                409,
                "POSITION_EXPIRED");
    }
}
