package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.APPROVER;
import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.OUTSIDER;
import static com.ebenyra.identitye2e.TenancyStack.OUTSIDE_APPROVER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.ChangeService;
import com.ebenyra.tenancypolicy.application.Command;
import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import com.ebenyra.tenancypolicy.domain.Principal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Two people, credentials, request limits and the isolation of tenants over every endpoint. */
class SecurityIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    @Test
    void aDecisionNeedsAnotherPersonTheSameContentAndAFreshAuthorizedRequester() {
        var org = stack.org();
        ok(org.tenantState("ACTIVE"));
        var requested = accepted(org.requestOperator(org.operator));
        UUID change = UUID.fromString(requested.text("changeId"));
        var seen = ok(stack.get(APPROVER, "/changes/" + change));
        assertThat(seen.text("digest")).isEqualTo(requested.text("digest"));
        assertThat(seen.body().get("content").get("operatorId").asString()).isEqualTo(org.operator.toString());
        String state = TenancyStack.state();

        // The requester holds no approval permission.
        refused(stack.decide(ORGANIZER, requested, "APPROVE"), 403, "FORBIDDEN");
        // And if a principal did hold both, its own request is still refused.
        var same = person("sandbox-organizer", org.tenant, null);
        assertThatThrownBy(() -> stack.service
                        .getBean(ChangeService.class)
                        .decide(new Command(same, TenancyStack.key(), "self"), change, requested.text("digest"), true))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("SAME_PRINCIPAL"));
        refused(
                stack.post(
                        APPROVER,
                        "/changes/" + change + "/decision",
                        body(null, "digest", "0".repeat(64), "decision", "APPROVE")),
                409,
                "CONTENT_CHANGED");
        Stubs.decision = RequesterAuthority.Decision.UNKNOWN;
        refused(stack.decide(APPROVER, requested, "APPROVE"), 503, "AUTHORITY_UNAVAILABLE");
        Stubs.decision = RequesterAuthority.Decision.DENIED;
        refused(stack.decide(APPROVER, requested, "APPROVE"), 409, "REQUESTER_NOT_AUTHORIZED");
        Stubs.reset();
        Stubs.answerAgeSeconds = 11;
        refused(stack.decide(APPROVER, requested, "APPROVE"), 503, "AUTHORITY_UNAVAILABLE");
        Stubs.reset();
        assertThat(TenancyStack.state()).isEqualTo(state);

        stack.approve(requested);
        String decided = TenancyStack.state();
        refused(stack.decide(APPROVER, requested, "APPROVE"), 409, "CHANGE_DECIDED");
        assertThat(TenancyStack.state()).isEqualTo(decided);
    }

    @Test
    void aRejectionExecutesNothingAndAnExpiredRequestCannotBeDecided() {
        var org = stack.org();
        var requested = accepted(org.requestJurisdiction("AR"));
        assertThat(ok(stack.decide(APPROVER, requested, "REJECT")).text("state"))
                .isEqualTo("REJECTED");
        assertThat(org.bookVersion()).isEqualTo(1);

        var expired = accepted(org.requestJurisdiction("AR"));
        TenancyStack.asOwner(
                "ALTER TABLE change_request DISABLE TRIGGER change_request_guard",
                "UPDATE change_request SET expires_at = now() - interval '1 second' WHERE id = '"
                        + expired.text("changeId") + "'",
                "ALTER TABLE change_request ENABLE TRIGGER change_request_guard");
        String state = TenancyStack.state();
        refused(stack.decide(APPROVER, expired, "APPROVE"), 409, "CHANGE_EXPIRED");
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    @Test
    void anotherTenantSeesNothingThroughAnyEndpoint() {
        var org = stack.org().active();
        UUID brand = UUID.randomUUID();
        ok(stack.post(ORGANIZER, org.path("/brands"), body(org.tenant, "brandId", brand, "name", "Brand")));
        UUID domain = UUID.randomUUID();
        ok(stack.post(
                ORGANIZER, "/domains", body(org.tenant, "domainId", domain, "host", "iso-" + domain + ".example.org")));
        var pending = accepted(org.requestProducts(Map.of("casino", false)));
        String state = TenancyStack.state();

        var outside = TenancyStack.outside();
        // Twice for each endpoint: naming the other tenant, and naming the caller's own with the other's identifiers.
        for (UUID named : List.of(org.tenant, outside.tenant())) {
            for (var call : commands(org, brand, domain).entrySet()) {
                Map<String, Object> command = new LinkedHashMap<>(call.getValue());
                // The tenant state command names its tenant in the path only.
                if (!call.getKey().startsWith("/tenants/")) {
                    command.put("tenantId", named);
                }
                command.put("idempotencyKey", TenancyStack.key());
                var response = stack.post(OUTSIDER, call.getKey(), command);
                // Naming the own tenant is refused by the scope. Naming the other one is the caller's own scope on
                // the routes of the tenant, which then know nothing of what is named; elsewhere the scope refuses.
                boolean unknown = !named.equals(org.tenant) && ofTheTenant(call.getKey());
                assertThat(response.status() + " " + response.code())
                        .as(call.getKey() + " as " + named)
                        .isEqualTo(unknown ? "404 NOT_FOUND" : "403 FORBIDDEN");
            }
        }
        refused(
                stack.get(OUTSIDER, "/policies/effective?tenantId=" + org.tenant + "&bookId=" + org.book),
                403,
                "FORBIDDEN");
        refused(
                stack.get(OUTSIDER, "/policies/effective?tenantId=" + outside.tenant() + "&bookId=" + org.book),
                403,
                "FORBIDDEN");
        refused(stack.get(OUTSIDER, "/changes/" + pending.text("changeId")), 404, "NOT_FOUND");
        refused(stack.get(OUTSIDER, "/changes/" + UUID.randomUUID()), 404, "NOT_FOUND");
        refused(stack.decide(OUTSIDE_APPROVER, pending, "APPROVE"), 404, "NOT_FOUND");
        refused(stack.decide(OUTSIDE_APPROVER, pending, "REJECT"), 404, "NOT_FOUND");
        refused(stack.get(OUTSIDER, "/directory"), 401, "UNAUTHENTICATED");
        refused(stack.get(OUTSIDER, "/directory/books/" + org.book), 401, "UNAUTHENTICATED");
        refused(stack.get(OUTSIDER, "/directory/chain?epoch=1&number=0"), 401, "UNAUTHENTICATED");
        refused(stack.get(OUTSIDER, "/fences?book=" + org.tenant + "/" + org.book), 401, "UNAUTHENTICATED");
        refused(stack.get(OUTSIDER, "/subject-security"), 401, "UNAUTHENTICATED");
        // The directory reader holds no read of subject security.
        refused(stack.get(TenancyStack.READER, "/subject-security"), 403, "FORBIDDEN");
        // Of no tenant: a caller of tenants has no part in the alarm of the identity witness.
        refused(
                stack.post(
                        OUTSIDER,
                        "/identity-witness/clearing",
                        Map.of("statement", "x", "firstSignature", "x", "secondSignature", "x")),
                401,
                "UNAUTHENTICATED");
        assertThat(TenancyStack.state()).isEqualTo(state);
        assertEveryRouteIsCovered(commands(org, brand, domain).keySet());
    }

    /** The reads that the matrix above calls, as route patterns. */
    private static final Set<String> READS = Set.of(
            "GET /policies/effective",
            "GET /changes/{}",
            "GET /directory",
            "GET /directory/books/{}",
            "GET /directory/chain",
            "GET /fences",
            "GET /subject-security",
            "POST /changes/{}/decision",
            "POST /identity-witness/clearing",
            "POST /tenants");

    /**
     * The routes come from the handler mappings of the running service: a route that the isolation matrix does not
     * call fails here. {@code POST /tenants} has no other tenant to hide: it creates its own, under the scope check.
     */
    private static void assertEveryRouteIsCovered(Set<String> called) {
        Set<String> routes = stack
                .service
                .getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                .getHandlerMethods()
                .keySet()
                .stream()
                .flatMap(info -> info.getPatternValues().stream()
                        .filter(pattern -> pattern.startsWith(TenancyStack.API))
                        .flatMap(pattern -> info.getMethodsCondition().getMethods().stream()
                                .map(method -> method.name() + " "
                                        + pattern.substring(TenancyStack.API.length())
                                                .replaceAll("\\{[^}]*}", "{}"))))
                .collect(Collectors.toSet());
        assertThat(routes).hasSize(30);
        Set<String> uncovered = routes.stream()
                .filter(route -> !READS.contains(route))
                .filter(route -> called.stream()
                        .noneMatch(path -> route.startsWith("POST ")
                                && path.matches(route.substring(5).replace("{}", "[^/]+"))))
                .collect(Collectors.toSet());
        assertThat(uncovered).isEmpty();
    }

    @Test
    void aBrandPolicyNeedsItsBookAndNobodyApprovesWhatTheyWrote() {
        UUID operator = UUID.randomUUID();
        var group = stack.organization(operator, 0, 1);
        UUID tenant = group.get(0).tenant();
        UUID brand = UUID.randomUUID();
        ok(stack.post(
                ORGANIZER, "/books/" + group.get(0).book() + "/brands", body(tenant, "brandId", brand, "name", "B")));
        String brandBundle = "BRAND:" + brand;
        int number = Integer.parseInt(ok(stack.post(
                        ORGANIZER,
                        "/policies/" + brandBundle + "/versions",
                        body(tenant, "values", Map.of("presentation.theme", "x"))))
                .text("number"));
        var pending =
                accepted(stack.submit(brandBundle, tenant, number, Instant.now().plusSeconds(3600)));

        // An approver of the tenant's other book neither reads nor decides it.
        refused(stack.get(TenancyStack.GROUP_APPROVER, "/changes/" + pending.text("changeId")), 404, "NOT_FOUND");
        refused(stack.decide(TenancyStack.GROUP_APPROVER, pending, "APPROVE"), 404, "NOT_FOUND");
        refused(stack.decide(TenancyStack.GROUP_APPROVER, pending, "REJECT"), 404, "NOT_FOUND");
        ok(stack.get(APPROVER, "/changes/" + pending.text("changeId")));
        stack.approve(pending);

        // The author is not the requester here, and still may not approve.
        String own = "BOOK:" + group.get(1).book();
        int written = Integer.parseInt(ok(stack.post(
                        ORGANIZER,
                        "/policies/" + own + "/versions",
                        body(tenant, "values", Map.of("presentation.theme", "y"))))
                .text("number"));
        var submitted = accepted(stack.post(
                TenancyStack.GROUP_WRITER,
                "/policies/" + own + "/versions/" + written + "/submission",
                body(tenant, "effectiveFrom", Instant.now().plusSeconds(3600).toString())));
        var author = person("sandbox-organizer", tenant, group.get(1).book());
        String state = TenancyStack.state();
        assertThatThrownBy(() -> stack.service
                        .getBean(ChangeService.class)
                        .decide(
                                new Command(author, TenancyStack.key(), "own"),
                                UUID.fromString(submitted.text("changeId")),
                                submitted.text("digest"),
                                true))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("SAME_PRINCIPAL");
                    assertThat(problem.getMessage()).contains("wrote");
                });
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    @Test
    void aCredentialForOneBookReachesNoOtherBookOfTheTenant() {
        UUID tenant = TenancyStack.TWIN_ONE.tenant();
        UUID book = TenancyStack.TWIN_ONE.book();
        ok(stack.post(ORGANIZER, "/tenants", body(null, "tenantId", tenant, "name", "Twin")));
        ok(stack.post(ORGANIZER, "/books", body(tenant, "bookId", book, "name", "One")));
        String state = TenancyStack.state();
        String path = "/books/" + book;

        Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        calls.put(path + "/brands", body(tenant, "brandId", UUID.randomUUID(), "name", "x"));
        calls.put(path + "/jurisdiction", body(tenant, "jurisdiction", "AR", "expectedVersion", 1));
        calls.put(path + "/products", body(tenant, "products", Map.of("casino", true), "expectedVersion", 1));
        calls.put(path + "/realm", body(tenant, "realmId", UUID.randomUUID(), "expectedVersion", 1));
        calls.put(
                path + "/scope-rollouts",
                body(tenant, "configurationRevision", "r", "servicesProbed", List.of("pricing-engine")));
        calls.put(path + "/activation", body(tenant, "expectedVersion", 1));
        calls.put(path + "/closure", body(tenant, "expectedVersion", 1));
        calls.put(path + "/suspension", body(tenant));
        calls.put("/policies/BOOK:" + book + "/versions", body(tenant, "values", Map.of("presentation.theme", "x")));
        calls.forEach((call, command) -> {
            var response = stack.post(TenancyStack.SIBLING, call, command);
            assertThat(response.status() + " " + response.code()).as(call).isEqualTo("403 FORBIDDEN");
        });
        refused(
                stack.get(TenancyStack.SIBLING, "/policies/effective?tenantId=" + tenant + "&bookId=" + book),
                403,
                "FORBIDDEN");
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    /** The routes whose scope is a tenant, not a book and not the path of a tenant. */
    private static boolean ofTheTenant(String path) {
        return List.of("/books", "/capital-pools", "/domains", "/operators").contains(path)
                || path.startsWith("/domains/")
                || path.startsWith("/operators/")
                || path.endsWith("/operator");
    }

    private static Map<String, Map<String, Object>> commands(TenancyStack.Org org, UUID brand, UUID domain) {
        Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        String bundle = "BOOK:" + org.book;
        UUID fresh = UUID.randomUUID();
        calls.put("/tenants/" + org.tenant + "/state", body(null, "state", "SUSPENDED"));
        calls.put("/operators", body(null, "operatorId", fresh, "name", "x"));
        calls.put("/operators/" + org.operator + "/state", body(null, "state", "SUSPENDED", "expectedVersion", 1));
        calls.put("/capital-pools", body(null, "capitalPoolId", fresh, "name", "x"));
        calls.put("/books", body(null, "bookId", org.book, "name", "x"));
        calls.put(org.path("/brands"), body(null, "brandId", fresh, "name", "x"));
        calls.put(org.path("/operator"), body(null, "operatorId", org.operator, "expectedVersion", 1));
        calls.put(org.path("/jurisdiction"), body(null, "jurisdiction", "AR", "expectedVersion", 1));
        calls.put(org.path("/products"), body(null, "products", Map.of("casino", true), "expectedVersion", 1));
        calls.put(org.path("/realm"), body(null, "realmId", fresh, "expectedVersion", 1));
        calls.put(
                org.path("/scope-rollouts"),
                body(null, "configurationRevision", "r", "servicesProbed", List.of("pricing-engine")));
        calls.put(org.path("/activation"), body(null, "expectedVersion", 1));
        calls.put(org.path("/closure"), body(null, "expectedVersion", 1));
        calls.put(org.path("/suspension"), body(null));
        calls.put("/domains", body(null, "domainId", fresh, "host", "x.example.org", "brandId", brand));
        calls.put("/domains/" + domain + "/proof", body(null));
        calls.put("/domains/" + domain + "/release", body(null));
        calls.put("/policies/" + bundle + "/versions", body(null, "values", Map.of("presentation.theme", "x")));
        calls.put(
                "/policies/" + bundle + "/versions/1/submission",
                body(null, "effectiveFrom", Instant.now().plusSeconds(60).toString()));
        calls.put("/policies/" + bundle + "/versions/1/withdrawal", body(null));
        return calls;
    }

    @Test
    void credentialsAreRequiredAndBodiesAreBounded() {
        refused(stack.get(null, "/directory"), 401, "UNAUTHENTICATED");
        refused(stack.get("unknown-token", "/directory"), 401, "UNAUTHENTICATED");
        String state = TenancyStack.state();
        String large = "{\"idempotencyKey\":\"large\",\"name\":\"" + "x".repeat(70_000) + "\"}";
        refused(stack.post(TenancyStack.READER, "/tenants", large), 413, "REQUEST_TOO_LARGE");
        // From the delegating caller the context is judged first, and no body of that size is taken either.
        refused(stack.post(ORGANIZER, "/tenants", large), 401, "UNAUTHENTICATED");
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    /** C3 clarification 1: a platform identifier and a tenant reference are never compared as one person. */
    @Test
    void requesterAndApproverOfDifferentNamespacesDecideNothing() {
        var org = stack.org();
        ok(org.tenantState("ACTIVE"));
        var requested = accepted(org.requestJurisdiction("AR"));
        TenancyStack.asOwner(
                "ALTER TABLE change_request DISABLE TRIGGER change_request_guard",
                "UPDATE change_request SET requester_scope_kind = 'PLATFORM' WHERE id = '" + requested.text("changeId")
                        + "'",
                "ALTER TABLE change_request ENABLE TRIGGER change_request_guard");
        String state = TenancyStack.state();

        refused(stack.decide(APPROVER, requested, "APPROVE"), 409, "PRINCIPAL_NAMESPACE");

        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    /** A person who holds the approval in this book, as a context would state it. */
    private static Principal person(String name, UUID tenant, UUID book) {
        return new Principal(
                name,
                Set.of(Principal.APPROVE),
                book == null ? Principal.Kind.TENANT : Principal.Kind.BOOK,
                tenant,
                book,
                new Principal.Origin("api-gateway", UUID.randomUUID(), 1));
    }
}
