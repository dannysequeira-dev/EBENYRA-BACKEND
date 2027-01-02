package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.body;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.ebenyra.tenancypolicy.application.IdentityWitnessService;
import com.ebenyra.tenancypolicy.config.HumanRoutes;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The real S01 and the real S02 against each other: S02 signs every context from the directory that it reads of S01, and
 * S01 asks S02 about the person behind a change (A-ORG-04, 09, 10, 12 and A-STF-04, 07, 09, 10). Each direction passes
 * through a forwarder that a test can cut.
 */
class JointIT {

    /** No stand-in of any other service. */
    @TestConfiguration(proxyBeanMethods = false)
    static class None {}

    private static final class Link {
        private final HttpClient http = HttpClient.newHttpClient();
        private final HttpServer server = IdentityStack.serve(this::forward);
        volatile String target;
        volatile boolean down;

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void forward(HttpExchange exchange) throws IOException {
            if (down || target == null) {
                IdentityStack.reply(exchange, 503, "{}");
                return;
            }
            var request = HttpRequest.newBuilder(URI.create(target + exchange.getRequestURI()))
                    .method(
                            exchange.getRequestMethod(),
                            HttpRequest.BodyPublishers.ofByteArray(
                                    exchange.getRequestBody().readAllBytes()));
            for (String name : new String[] {"Authorization", "Content-Type"}) {
                String value = exchange.getRequestHeaders().getFirst(name);
                if (value != null) {
                    request.header(name, value);
                }
            }
            try {
                var answer = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                IdentityStack.reply(exchange, answer.statusCode(), answer.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Link TO_S01 = new Link();
    private static final Link TO_S02 = new Link();
    private static ConfigurableApplicationContext identity;
    private static ConfigurableApplicationContext tenancy;

    @BeforeAll
    static void start() {
        // The platform and jurisdiction policy that every book needs.
        TenancyStack.shared();
        // The instance of the other tests reads a stand-in directory into the same database: it rests meanwhile, and
        // what it witnessed of that directory is forgotten.
        IdentityStack.shared();
        IdentityStack.DIRECTORY.down = true;
        forgetDirectory();
        identity = IdentityStack.start(
                1,
                "--EBENYRA_TENANCY_URL=" + TO_S01.url(),
                "--ebenyra.identity.presenters[api-gateway].targets[tenancy-policy]=tenancy:tenant.write,"
                        + "tenancy:org.write,tenancy:book.configure,tenancy:book.activate,tenancy:book.rollout,"
                        + "tenancy:book.suspend,tenancy:domain.write,tenancy:policy.write,tenancy:policy.read,"
                        + "tenancy:change.approve",
                "--ebenyra.identity.askers[tenancy-policy]=tenancy:tenant.write,tenancy:org.write,"
                        + "tenancy:book.configure,tenancy:book.activate,tenancy:domain.write,tenancy:policy.write",
                "--ebenyra.auth.callers.tenancy-policy.permissions=identity:security-chain.read,"
                        + "identity:staff-security.read,identity:tenant-recovery.read,identity:operator-change,"
                        + "identity:standing-authority");
        TO_S02.target = "http://localhost:" + identity.getEnvironment().getProperty("local.server.port");
        tenancy = TenancyStack.start(
                None.class,
                1,
                "--EBENYRA_CALLER_EDGE_SHA256=" + TenancyStack.sha(IdentityStack.GATEWAY),
                "--EBENYRA_CALLER_IDENTITY_SHA256=" + TenancyStack.sha(IdentityStack.DIRECTORY_TOKEN),
                "--ebenyra.tenancy.identity-url=" + TO_S02.url(),
                "--ebenyra.tenancy.identity-token=" + IdentityStack.WITNESS,
                "--ebenyra.delegated-context.jwks-url=" + TO_S02.url() + "/internal/v1/identity/jwks",
                "--ebenyra.delegated-context.jwks-token=" + IdentityStack.WITNESS);
        TO_S01.target = TenancyStack.url(tenancy);
    }

    @AfterAll
    static void stop() {
        tenancy.close();
        identity.close();
        forgetDirectory();
        IdentityStack.DIRECTORY.down = false;
    }

    private static void forgetDirectory() {
        IdentityStack.asOwner(
                "ALTER TABLE directory_witness DISABLE TRIGGER directory_witness_keep",
                "DELETE FROM directory_witness",
                "ALTER TABLE directory_witness ENABLE TRIGGER directory_witness_keep");
    }

    /** A person of staff with the handle of a session of S02. */
    private record Person(AuthorityFixture.Staff staff, UUID grant) {}

    private static final class World {
        final UUID tenant = UUID.randomUUID();
        final UUID book = UUID.randomUUID();
        final UUID operator = UUID.randomUUID();
        final AuthorityFixture.Staff platform = AuthorityFixture.staff();
        final Person one;
        final Person two;

        World() {
            AuthorityFixture.template(platform, null, "a001", "PLATFORM", null);
            one = administrator(tenant);
            two = administrator(tenant);
            TenancyStack.ok(act(
                    platform,
                    "tenancy:tenant.write",
                    null,
                    null,
                    "/tenants",
                    body(null, "tenantId", tenant, "name", "Joint")));
            // S02 permits nothing of tenant scope while the tenant is PROVISIONING: it is activated first.
            IdentityStack.awaitDirectory();
            TenancyStack.ok(act(
                    platform,
                    "tenancy:tenant.write",
                    null,
                    null,
                    "/tenants/" + tenant + "/state",
                    body(null, "state", "ACTIVE", "expectedVersion", version("tenant", tenant))));
            IdentityStack.awaitDirectory();
            TenancyStack.ok(inTenant(one, "tenancy:org.write", "/operators", "operatorId", operator, "name", "O"));
            TenancyStack.ok(inTenant(one, "tenancy:org.write", "/books", "bookId", book, "name", "B"));
            IdentityStack.awaitDirectory();
        }

        /** The Tenant Administrator of the role templates. A grant that ended is never revived: another is given. */
        private static UUID appoint(AuthorityFixture.Staff staff, UUID tenant) {
            return AuthorityFixture.template(staff, tenant, "a010", "TENANT", null);
        }

        private static Person administrator(UUID tenant) {
            var staff = AuthorityFixture.staff();
            UUID grant = appoint(staff, tenant);
            return new Person(staff, grant);
        }

        TenancyStack.Response inTenant(Person person, String permission, String path, Object... entries) {
            return act(person.staff(), permission, tenant, null, path, body(tenant, entries));
        }

        TenancyStack.Response onBook(Person person, String permission, String suffix, Object... entries) {
            return act(person.staff(), permission, tenant, book, "/books/" + book + suffix, body(tenant, entries));
        }

        TenancyStack.Response configure(String suffix, Object name, Object value) {
            return onBook(one, "tenancy:book.configure", suffix, name, value, "expectedVersion", version("book", book));
        }

        Sent decision(Person person, TenancyStack.Response requested, boolean bookScope, String digest) {
            return sent(
                    person.staff(),
                    "tenancy:change.approve",
                    tenant,
                    bookScope ? book : null,
                    "/changes/" + requested.text("changeId") + "/decision",
                    body(null, "digest", digest, "decision", "APPROVE"));
        }

        TenancyStack.Response approve(TenancyStack.Response requested, boolean bookScope) {
            return decision(two, requested, bookScope, requested.text("digest")).send();
        }

        World ready() {
            TenancyStack.ok(approve(
                    TenancyStack.accepted(inTenant(
                            one,
                            "tenancy:org.write",
                            "/books/" + book + "/operator",
                            "operatorId",
                            operator,
                            "expectedVersion",
                            version("book", book))),
                    false));
            TenancyStack.ok(approve(TenancyStack.accepted(configure("/jurisdiction", "jurisdiction", "AR")), true));
            TenancyStack.ok(approve(
                    TenancyStack.accepted(configure("/products", "products", Map.of("sportsbook", true))), true));
            TenancyStack.ok(approve(TenancyStack.accepted(configure("/realm", "realmId", UUID.randomUUID())), true));
            TenancyStack.ok(onBook(
                    one,
                    "tenancy:book.rollout",
                    "/scope-rollouts",
                    "configurationRevision",
                    "rev-1",
                    "servicesProbed",
                    TenancyStack.WORKLOADS));
            IdentityStack.awaitDirectory();
            return this;
        }

        TenancyStack.Response activation() {
            return onBook(one, "tenancy:book.activate", "/activation", "expectedVersion", version("book", book));
        }

        String bookState() {
            return TenancyStack.value("SELECT state FROM book WHERE id = ?", book);
        }

        String fence() {
            return TenancyStack.value("SELECT state FROM book_fence WHERE book_id = ?", book);
        }
    }

    private static long version(String table, UUID id) {
        return TenancyStack.count("SELECT version FROM " + table + " WHERE id = ?", id);
    }

    /** A request of a person with the context that S02 signed for it, or the refusal of S02. */
    private record Sent(HttpRequest request, TenancyStack.Response refusal) {
        TenancyStack.Response send() {
            if (refusal != null) {
                return refusal;
            }
            try {
                var answer = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
                return new TenancyStack.Response(answer.statusCode(), TenancyStack.JSON.readTree(answer.body()));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private static Sent sent(
            AuthorityFixture.Staff staff, String permission, UUID tenant, UUID book, String path, Object content) {
        String text = TenancyStack.JSON.writeValueAsString(content);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        String full = TenancyStack.API + path;
        DelegatedRoute route = HumanRoutes.all().stream()
                .filter(candidate -> Persons.matches(candidate, "POST", full))
                .findFirst()
                .orElseThrow();
        var binding = RequestBinding.of(
                route.operation(), route.operationKey().apply(bytes, null), "POST", full, null, bytes);
        Map<String, Object> evaluation = new LinkedHashMap<>();
        evaluation.put("handle", staff.handle());
        evaluation.put("target", "tenancy-policy");
        evaluation.put("required", List.of(permission));
        evaluation.put("scopeKind", book != null ? "BOOK" : tenant != null ? "TENANT" : "PLATFORM");
        evaluation.put("tenantId", tenant);
        evaluation.put("bookId", book);
        evaluation.put("accessClass", "MUTATE");
        evaluation.put("operation", binding.operation());
        evaluation.put("operationKey", binding.operationKey());
        evaluation.put("requestHash", binding.requestHash());
        var issued = IdentityStack.call(identity, IdentityStack.GATEWAY, "POST", "/evaluations", evaluation);
        if (issued.status() != 200) {
            return new Sent(null, new TenancyStack.Response(issued.status(), issued.body()));
        }
        return new Sent(
                HttpRequest.newBuilder(URI.create(TenancyStack.url(tenancy) + full))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + IdentityStack.GATEWAY)
                        .header(DelegatedContext.HEADER, issued.text("context"))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                null);
    }

    private static TenancyStack.Response act(
            AuthorityFixture.Staff staff, String permission, UUID tenant, UUID book, String path, Object content) {
        return sent(staff, permission, tenant, book, path, content).send();
    }

    @Test
    void aBookIsActivatedByTwoRealPeopleAndNotWithoutEachCondition() {
        World world = new World();
        // A-ORG-04: a new book is not operational.
        assertThat(world.activation().status()).isEqualTo(409);
        world.ready();

        AuthorityFixture.revoke(world.two.grant());
        TenancyStack.Response alone = world.activation();
        assertThat(alone.status()).as(alone.body().toString()).isEqualTo(409);
        assertThat(alone.body().toString()).containsIgnoringCase("administrator");
        World.appoint(world.two.staff(), world.tenant);

        var requested = TenancyStack.accepted(world.activation());
        // The requester cannot be the second person.
        TenancyStack.refused(
                world.decision(world.one, requested, true, requested.text("digest"))
                        .send(),
                409,
                "SAME_PRINCIPAL");
        TenancyStack.ok(world.approve(requested, true));

        assertThat(world.bookState()).isEqualTo("ACTIVE");
        UUID change = UUID.fromString(requested.text("changeId"));
        assertThat(TenancyStack.value(
                        "SELECT requester_scope_kind || ' ' || requester_workload FROM change_request WHERE id = ?",
                        change))
                .isEqualTo("BOOK api-gateway");
        assertThat(TenancyStack.count(
                        "SELECT count(*) FROM change_decision WHERE change_id = ? AND approver_decision_id IS NOT NULL "
                                + "AND requester_authority_id IS NOT NULL",
                        change))
                .isOne();
        assertThat(TenancyStack.count(
                        "SELECT count(*) FROM audit_record WHERE tenant_id = ? AND (decision_id IS NULL "
                                + "OR workload <> 'api-gateway')",
                        world.tenant))
                .isZero();
    }

    /**
     * After a new epoch of S01 nothing counts until two people confirm it: the tenant by the platform, the book by a
     * new attestation of its rollout and an activation (ADR-032).
     */
    @Test
    void aNewEpochOfTenancyIsConfirmedAgainByTwoPeople() {
        World world = new World().ready();
        TenancyStack.ok(world.approve(TenancyStack.accepted(world.activation()), true));
        var approver = AuthorityFixture.staff();
        AuthorityFixture.template(approver, null, "a004", "PLATFORM", null);

        TenancyStack.asOwner("UPDATE security_epoch SET epoch = epoch + 1");
        IdentityStack.awaitDirectory();

        var reactivation = TenancyStack.accepted(act(
                world.platform,
                "tenancy:tenant.write",
                null,
                null,
                "/tenants/" + world.tenant + "/state",
                body(null, "state", "ACTIVE", "expectedVersion", version("tenant", world.tenant))));
        TenancyStack.ok(act(
                approver,
                "tenancy:change.approve",
                null,
                null,
                "/changes/" + reactivation.text("changeId") + "/decision",
                body(null, "digest", reactivation.text("digest"), "decision", "APPROVE")));
        IdentityStack.awaitDirectory();
        // Without the attestation of this epoch the book stays unconfirmed.
        assertThat(world.activation().status()).isEqualTo(409);

        TenancyStack.ok(world.onBook(
                world.one,
                "tenancy:book.rollout",
                "/scope-rollouts",
                "configurationRevision",
                "rev-2",
                "servicesProbed",
                TenancyStack.WORKLOADS));
        IdentityStack.awaitDirectory();
        TenancyStack.ok(world.approve(TenancyStack.accepted(world.activation()), true));

        assertThat(world.bookState()).isEqualTo("ACTIVE");
        assertThat(world.fence()).isEqualTo("OPEN");
    }

    /** Platform policy: written by one holder of the platform roles, approved by another. */
    @Test
    void aPlatformPolicyTakesAPlatformAuthorAndAPlatformApprover() {
        var author = AuthorityFixture.staff();
        var approver = AuthorityFixture.staff();
        AuthorityFixture.template(author, null, "a003", "PLATFORM", null);
        AuthorityFixture.template(author, null, "a004", "PLATFORM", null);
        AuthorityFixture.template(approver, null, "a004", "PLATFORM", null);
        var draft = TenancyStack.ok(act(
                author,
                "tenancy:policy.write",
                null,
                null,
                "/policies/PLATFORM/versions",
                body(null, "values", Map.of("session.max-idle-minutes", "30"))));
        String path = "/policies/PLATFORM/versions/" + draft.text("number");
        var submitted = TenancyStack.accepted(act(
                author,
                "tenancy:policy.write",
                null,
                null,
                path + "/submission",
                body(null, "effectiveFrom", Instant.now().plusSeconds(86_400).toString())));
        var decision = body(null, "digest", submitted.text("digest"), "decision", "APPROVE");
        String deciding = "/changes/" + submitted.text("changeId") + "/decision";

        TenancyStack.refused(
                act(author, "tenancy:change.approve", null, null, deciding, decision), 409, "SAME_PRINCIPAL");
        TenancyStack.ok(act(
                approver,
                "tenancy:change.approve",
                null,
                null,
                deciding,
                body(null, "digest", submitted.text("digest"), "decision", "APPROVE")));
        // Nothing of the other tests changes: the version is not yet in force, and it is withdrawn.
        TenancyStack.ok(act(author, "tenancy:policy.write", null, null, path + "/withdrawal", body(null)));
    }

    /** The witness of S02 judges a declared recovery by the floor of S02, not by the one of S01. */
    @Test
    void theWitnessKnowsTheFloorOfTheIdentityService() {
        // The floor of tenancy itself is another one: it is closed here, and the witness does not read it.
        try (var other = TenancyStack.start(None.class, 9, "--EBENYRA_IDENTITY_EPOCH_FLOOR=1")) {
            Object declaration = ReflectionTestUtils.getField(other.getBean("identityWitnessService"), "declaration");
            assertThat(((IdentityWitnessService.Declaration) declaration).epochFloor())
                    .isEqualTo(1);
        }
    }

    /** A-STF-09: a requester who since lost authority or is locked, and S02 not answering: refused. */
    @Test
    void aChangeIsRefusedWhenItsRequesterLostAuthorityOrNothingAnswers() {
        World world = new World();
        var requested = TenancyStack.accepted(world.configure("/jurisdiction", "jurisdiction", "AR"));
        String digest = requested.text("digest");

        AuthorityFixture.revoke(world.one.grant());
        TenancyStack.refused(world.approve(requested, true), 409, "REQUESTER_NOT_AUTHORIZED");
        World.appoint(world.one.staff(), world.tenant);

        IdentityStack.asOwner("UPDATE subject SET state = 'LOCKED' WHERE id = '"
                + world.one.staff().subject() + "'");
        TenancyStack.refused(world.approve(requested, true), 409, "REQUESTER_NOT_AUTHORIZED");
        IdentityStack.asOwner("UPDATE subject SET state = 'ACTIVE' WHERE id = '"
                + world.one.staff().subject() + "'");

        Sent decision = world.decision(world.two, requested, true, digest);
        TO_S02.down = true;
        try {
            TenancyStack.refused(decision.send(), 503, "AUTHORITY_UNAVAILABLE");
        } finally {
            TO_S02.down = false;
        }
        TenancyStack.refused(
                world.decision(world.two, requested, true, "0".repeat(64)).send(), 409, "CONTENT_CHANGED");
        TenancyStack.ok(world.approve(requested, true));
    }

    /** A-STF-04, A-STF-10: no staff permission without a second factor, and none in a tenant without a grant. */
    @Test
    void nothingWithoutASecondFactorOrAGrantInTheTenant() {
        World world = new World();
        var attempt = act(
                world.platform,
                "tenancy:org.write",
                world.tenant,
                null,
                "/books",
                body(world.tenant, "bookId", UUID.randomUUID(), "name", "Of the platform"));
        assertThat(attempt.status()).as(attempt.body().toString()).isEqualTo(404);

        IdentityStack.asOwner("DELETE FROM totp_factor WHERE subject_id = '"
                + world.one.staff().subject() + "'");
        var unprotected = world.configure("/jurisdiction", "jurisdiction", "AR");
        assertThat(unprotected.status()).as(unprotected.body().toString()).isEqualTo(403);
        assertThat(TenancyStack.count("SELECT count(*) FROM change_request WHERE book_id = ?", world.book))
                .isZero();
    }

    /** A-STF-07: after a revocation nothing new is signed, and what was signed before dies within its lifetime. */
    @Test
    void aRevokedPersonCommandsNothingBeyondTheLifetimeOfAContext() {
        World world = new World();
        Sent before = sent(
                world.one.staff(),
                "tenancy:org.write",
                world.tenant,
                null,
                "/books",
                body(world.tenant, "bookId", UUID.randomUUID(), "name", "Late"));
        assertThat(before.refusal()).isNull();
        AuthorityFixture.revoke(world.one.grant());
        var after =
                world.inTenant(world.one, "tenancy:org.write", "/books", "bookId", UUID.randomUUID(), "name", "After");
        assertThat(after.status()).as(after.body().toString()).isEqualTo(404);

        TenancyStack.waitUntil(Instant.now().plusSeconds(11));
        TenancyStack.refused(before.send(), 401, "UNAUTHENTICATED");
    }

    /** A-ORG-09: activation against suspension of the same book ends in one stated state. */
    @Test
    @SuppressWarnings("try")
    void anActivationAgainstASuspensionEndsInOneState() {
        World world = new World().ready();
        var requested = TenancyStack.accepted(world.activation());
        Sent activate = world.decision(world.two, requested, true, requested.text("digest"));
        Sent suspend = sent(
                world.one.staff(),
                "tenancy:book.suspend",
                world.tenant,
                world.book,
                "/books/" + world.book + "/suspension",
                body(world.tenant));
        CompletableFuture<TenancyStack.Response> first;
        CompletableFuture<TenancyStack.Response> second;
        try (var held = new TenancyStack.Held("SELECT * FROM book WHERE id = '" + world.book + "' FOR UPDATE")) {
            first = CompletableFuture.supplyAsync(activate::send);
            second = CompletableFuture.supplyAsync(suspend::send);
            TenancyStack.awaitBlocked(2);
        }
        TenancyStack.Response activated = first.join();
        TenancyStack.Response suspended = second.join();

        assertThat(activated.status()).as(activated.body().toString()).isIn(200, 409);
        assertThat(suspended.status()).as(suspended.body().toString()).isIn(200, 409);
        if ("ACTIVE".equals(world.bookState())) {
            assertThat(world.fence()).isEqualTo("OPEN");
            assertThat(suspended.status()).isEqualTo(409);
        } else {
            assertThat(world.fence()).isEqualTo("BLOCKED");
        }
    }

    /** A-ORG-10, A-ORG-12: a second person for a publication, and a directory that S02 refuses once it is old. */
    @Test
    void aPublicationTakesTwoPeopleAndAnOldDirectoryDenies() {
        World world = new World();
        String bundle = "TENANT:" + world.tenant;
        var version = TenancyStack.ok(world.inTenant(
                world.one,
                "tenancy:policy.write",
                "/policies/" + bundle + "/versions",
                "values",
                Map.of("session.max-idle-minutes", "20")));
        var submitted = TenancyStack.accepted(world.inTenant(
                world.one,
                "tenancy:policy.write",
                "/policies/" + bundle + "/versions/" + version.text("number") + "/submission",
                "effectiveFrom",
                Instant.now().plusSeconds(3600).toString()));
        TenancyStack.refused(
                world.decision(world.one, submitted, false, submitted.text("digest"))
                        .send(),
                409,
                "SAME_PRINCIPAL");
        TenancyStack.ok(world.approve(submitted, false));

        IdentityStack.awaitDirectory();
        var fresh =
                world.inTenant(world.one, "tenancy:org.write", "/books", "bookId", UUID.randomUUID(), "name", "Fresh");
        TenancyStack.ok(fresh);
        TO_S01.down = true;
        try {
            IdentityStack.pause(6_000);
            var old = world.inTenant(
                    world.one, "tenancy:org.write", "/books", "bookId", UUID.randomUUID(), "name", "Old");
            assertThat(old.status()).as(old.body().toString()).isIn(403, 503);
        } finally {
            TO_S01.down = false;
        }
    }
}
