package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.AuthorityFixture.binding;
import static com.ebenyra.identitye2e.AuthorityFixture.change;
import static com.ebenyra.identitye2e.AuthorityFixture.evaluate;
import static com.ebenyra.identitye2e.AuthorityFixture.evaluation;
import static com.ebenyra.identitye2e.AuthorityFixture.expect;
import static com.ebenyra.identitye2e.AuthorityFixture.grant;
import static com.ebenyra.identitye2e.AuthorityFixture.read;
import static com.ebenyra.identitye2e.AuthorityFixture.restrict;
import static com.ebenyra.identitye2e.AuthorityFixture.revoke;
import static com.ebenyra.identitye2e.AuthorityFixture.withOptional;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.value;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.identitye2e.AuthorityFixture.Org;
import com.ebenyra.identitye2e.AuthorityFixture.Staff;
import com.ebenyra.infrastructure.delegatedcontext.ContextRefused;
import com.ebenyra.infrastructure.delegatedcontext.ContextScope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Evaluation, signed contexts and the keys (T301, T302, T304, T305): over HTTP against the real database, verified by
 * the module that the owners take.
 */
class AuthorizationIT {

    private static IdentityStack stack;

    @BeforeAll
    static void start() {
        stack = IdentityStack.shared();
        IdentityStack.awaitDirectory();
    }

    @AfterEach
    void release() {
        IdentityStack.beforeSigning = () -> {};
    }

    @Test
    void signsOneBoundContextThatOnlyItsAudienceAccepts() {
        Org org = AuthorityFixture.org();
        Org other = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct", "trading:read");
        grant(staff, other.tenant(), "BOOK", other.book(), "trading:instruct");

        var issued = change(stack, staff, org, "trading:instruct");
        assertThat(issued.status()).as(issued.body().toString()).isEqualTo(200);

        var owner = AuthorityFixture.owner(stack, "trading-operations");
        DelegatedContext context = owner.verifier().verify(issued.text("context"), "api-gateway", binding());
        assertThat(context.scope()).isEqualTo(new ContextScope.Book(org.tenant(), org.book(), null));
        assertThat(context.permissions()).containsExactly("trading:instruct");
        assertThat(context.expiresAt() - context.issuedAt()).isEqualTo(10);
        assertThat(context.decisionId()).hasToString(issued.text("decisionId"));
        // F012-08: references of the tenant, never the global identifiers.
        assertThat(context.subject()).isNotEqualTo(staff.subject().toString());
        assertThat(context.sessionId()).isNotEqualTo(staff.session());
        var elsewhere = owner.verifier()
                .verify(change(stack, staff, other, "trading:instruct").text("context"), "api-gateway", binding());
        assertThat(elsewhere.subject()).isNotEqualTo(context.subject());
        assertThat(elsewhere.sessionId()).isNotEqualTo(context.sessionId());
        var again = owner.verifier()
                .verify(change(stack, staff, org, "trading:instruct").text("context"), "api-gateway", binding());
        assertThat(again.subject()).isEqualTo(context.subject());

        // A context for one service is refused by another, and from another workload.
        assertThatThrownBy(() -> AuthorityFixture.owner(stack, "market-publication")
                        .verifier()
                        .verify(issued.text("context"), "api-gateway", binding()))
                .hasMessage("AUDIENCE");
        assertThatThrownBy(() -> owner.verifier().verify(issued.text("context"), "trading-operations", binding()))
                .hasMessage("PRESENTER");
        assertThat(value(
                        "SELECT concat_ws('|', outcome, operation, operation_key, request_hash, access_class) "
                                + "FROM decision WHERE context_id = ?",
                        context.id()))
                // The record keeps the HMAC of the hash under the key of the stack (32 zero bytes), not the hash.
                .isEqualTo(
                        "PERMITTED|s13.instruction.give|key-1|hmac1:dfe74a14538c41acde3d724b16b34f07bf5f20091ce3e3e0daa3c38196a73d40|MUTATE");

        var reading = read(stack, staff, org, "trading:read");
        var read = owner.verifier().verify(reading.text("context"), "api-gateway", null);
        assertThat(read.expiresAt() - read.issuedAt()).isEqualTo(30);
    }

    @Test
    void deniesInTheStatedOrderAndRecordsWhy() {
        Org org = AuthorityFixture.org();
        Org foreign = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct", "trading:read", "trading:protect");

        // A scope that the person cannot see is not found: no grant in the tenant, a foreign book, an unknown one.
        expect(read(stack, staff, foreign, "trading:read"), 404, "NOT_FOUND");
        expect(
                read(stack, staff, new Org(org.tenant(), org.operator(), foreign.book()), "trading:read"),
                404,
                "NOT_FOUND");
        expect(
                read(stack, staff, new Org(org.tenant(), org.operator(), UUID.randomUUID()), "trading:read"),
                404,
                "NOT_FOUND");
        expect(read(stack, staff, org, "board:withdraw"), 403, "FORBIDDEN");
        expect(change(stack, staff, org, "trading:publish"), 403, "FORBIDDEN");
        // A READ context carries reading permissions only.
        expect(read(stack, staff, org, "trading:instruct"), 403, "FORBIDDEN");
        // The permission is of tenant scope, and a book is asked.
        expect(change(stack, staff, org, "events:write"), 403, "FORBIDDEN");
        // The presenter may not ask that target for it.
        var presented = evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "READ", "feed:read");
        expect(evaluate(stack, presented), 403, "FORBIDDEN");
        assertThat(count("SELECT count(*) FROM decision WHERE subject_id = ? AND outcome = 'REFUSED'", staff.subject()))
                .isEqualTo(7);
        assertThat(value(
                        "SELECT string_agg(DISTINCT reason, ',' ORDER BY reason) FROM decision WHERE subject_id = ?",
                        staff.subject()))
                .isEqualTo("CLASS,NOT_HELD,NO_GRANT_IN_SCOPE,SCOPE_KIND,SCOPE_UNKNOWN");

        // Only an optional permission that is held and allowed is given.
        var optional = withOptional(
                evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "MUTATE", "trading:protect"),
                "trading:instruct",
                "trading:publish");
        assertThat(evaluate(stack, optional).body().path("permissions").toString())
                .isEqualTo("[\"trading:instruct\",\"trading:protect\"]");

        // A change needs its binding, a read carries none.
        var unbound = evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "MUTATE", "trading:instruct");
        unbound.remove("requestHash");
        expect(evaluate(stack, unbound), 400, "EVALUATION_INVALID");
        var bound = evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "READ", "trading:read");
        bound.put("operationKey", "key-1");
        expect(evaluate(stack, bound), 400, "EVALUATION_INVALID");

        // No session, no subject: counted by minute, no decision row.
        long rows = count("SELECT count(*) FROM decision");
        expect(
                evaluate(stack, evaluation("unknown-handle", "BOOK", org.tenant(), org.book(), "READ", "trading:read")),
                403,
                "SESSION_INVALID");
        assertThat(count("SELECT count(*) FROM decision")).isEqualTo(rows);
        assertThat(count("SELECT sum(count) FROM refusal_count WHERE reason = 'EVALUATION_SESSION'"))
                .isPositive();
        // Only a registered presenter evaluates at all.
        assertThat(IdentityStack.call(stack.service, IdentityStack.TRADING, "POST", "/evaluations", optional)
                        .status())
                .isEqualTo(403);
    }

    @Test
    void theUsableStateOfTheBookDecidesWhatWorks() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(
                staff,
                org.tenant(),
                "TENANT",
                null,
                "trading:instruct",
                "trading:read",
                "trading:protect",
                "events:write");

        AuthorityFixture.book(org.tenant(), org.book(), org.operator(), "SUSPENDED");
        AuthorityFixture.tenant(org.tenant(), "SUSPENDED");
        IdentityStack.awaitDirectory();

        expect(change(stack, staff, org, "trading:instruct"), 403, "FORBIDDEN");
        assertThat(change(stack, staff, org, "trading:protect").status()).isEqualTo(200);
        assertThat(read(stack, staff, org, "trading:read").status()).isEqualTo(200);
        // Events and markets go on while the tenant is suspended.
        var event = evaluation(staff.handle(), "TENANT", org.tenant(), null, "MUTATE", "events:write");
        assertThat(evaluate(stack, event).status()).isEqualTo(200);

        AuthorityFixture.tenant(org.tenant(), "CLOSED");
        IdentityStack.awaitDirectory();
        expect(evaluate(stack, event), 403, "FORBIDDEN");
    }

    @Test
    void accessScopesJoinAndFollowTheDirectory() {
        Org org = AuthorityFixture.org();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        UUID operatorTwo = UUID.randomUUID();
        AuthorityFixture.book(org.tenant(), second, operatorTwo, "ACTIVE");
        AuthorityFixture.book(org.tenant(), third, operatorTwo, "ACTIVE");
        IdentityStack.awaitDirectory();
        Org a2 = new Org(org.tenant(), operatorTwo, second);
        Org a3 = new Org(org.tenant(), operatorTwo, third);
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        grant(staff, org.tenant(), "BOOK", second, "trading:read");

        assertThat(change(stack, staff, org, "trading:instruct").status()).isEqualTo(200);
        assertThat(read(stack, staff, a2, "trading:read").status()).isEqualTo(200);
        expect(change(stack, staff, a2, "trading:instruct"), 403, "FORBIDDEN");
        expect(read(stack, staff, a3, "trading:read"), 403, "FORBIDDEN");

        Staff everywhere = AuthorityFixture.staff();
        grant(everywhere, org.tenant(), "ALL_BOOKS", null, "trading:instruct", "events:write");
        Staff ofOperator = AuthorityFixture.staff();
        grant(ofOperator, org.tenant(), "OPERATOR_BOOKS", org.operator(), "trading:instruct");
        long rows = count("SELECT count(*) FROM access_grant");
        UUID added = UUID.randomUUID();
        AuthorityFixture.book(org.tenant(), added, operatorTwo, "DRAFT");
        IdentityStack.awaitDirectory();
        Org fresh = new Org(org.tenant(), operatorTwo, added);
        // Before activation it does not trade; after it, ALL_BOOKS needs no new row.
        expect(change(stack, everywhere, fresh, "trading:instruct"), 403, "FORBIDDEN");
        AuthorityFixture.book(org.tenant(), added, operatorTwo, "ACTIVE");
        IdentityStack.awaitDirectory();
        assertThat(change(stack, everywhere, fresh, "trading:instruct").status())
                .isEqualTo(200);
        // ALL_BOOKS is no tenant scope: events stay closed to it (A-STF-22).
        expect(
                evaluate(
                        stack, evaluation(everywhere.handle(), "TENANT", org.tenant(), null, "MUTATE", "events:write")),
                403,
                "FORBIDDEN");

        expect(change(stack, ofOperator, fresh, "trading:instruct"), 403, "FORBIDDEN");
        AuthorityFixture.book(org.tenant(), added, org.operator(), "ACTIVE");
        IdentityStack.awaitDirectory();
        assertThat(change(stack, ofOperator, fresh, "trading:instruct").status())
                .isEqualTo(200);
        assertThat(count("SELECT count(*) FROM access_grant")).isEqualTo(rows);
    }

    @Test
    void restrictionsExpiryWithdrawalAndPairsOnlyTakeAway() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        UUID all = grant(staff, org.tenant(), "TENANT", null, "trading:instruct", "events:write", "trading:read");
        var events = evaluation(staff.handle(), "TENANT", org.tenant(), null, "MUTATE", "events:write");

        UUID book = restrict(staff, org.tenant(), "BOOK", org.book());
        expect(change(stack, staff, org, "trading:instruct"), 403, "FORBIDDEN");
        // A restriction for a book never touches what belongs to the tenant.
        assertThat(evaluate(stack, events).status()).isEqualTo(200);
        IdentityStack.asOwner("UPDATE restriction SET lifted_at = now() WHERE id = '" + book + "'");
        assertThat(change(stack, staff, org, "trading:instruct").status()).isEqualTo(200);
        UUID desk = restrict(staff, org.tenant(), "DESK", null);
        expect(evaluate(stack, events), 403, "FORBIDDEN");
        assertThat(change(stack, staff, org, "trading:instruct").status()).isEqualTo(200);
        IdentityStack.asOwner("UPDATE restriction SET lifted_at = now() WHERE id = '" + desk + "'");
        restrict(staff, org.tenant(), "TENANT", null);
        expect(read(stack, staff, org, "trading:read"), 403, "FORBIDDEN");

        Staff expiring = AuthorityFixture.staff();
        UUID ending = grant(expiring, org.tenant(), "BOOK", org.book(), "trading:read");
        IdentityStack.asOwner("UPDATE access_grant SET expires_at = '"
                + IdentityStack.CLOCK.instant().plusSeconds(60) + "' WHERE id = '" + ending + "'");
        assertThat(read(stack, expiring, org, "trading:read").status()).isEqualTo(200);
        IdentityStack.CLOCK.advance(Duration.ofSeconds(61));
        // The grant ends at its time without a job.
        expect(read(stack, expiring, org, "trading:read"), 404, "NOT_FOUND");

        Staff withdrawn = AuthorityFixture.staff();
        UUID role = grant(withdrawn, org.tenant(), "BOOK", org.book(), "trading:read");
        IdentityStack.asOwner("UPDATE role_version SET withdrawn_at = now() WHERE role_id = "
                + "(SELECT role_id FROM access_grant WHERE id = '" + role + "')");
        expect(read(stack, withdrawn, org, "trading:read"), 404, "NOT_FOUND");

        Staff models = AuthorityFixture.staff();
        grant(models, org.tenant(), "BOOK", org.book(), "models:write", "models:approve");
        // The write half of the pair is denied; the approval stays.
        expect(change(stack, models, org, "models:write"), 403, "FORBIDDEN");
        assertThat(change(stack, models, org, "models:approve").status()).isEqualTo(200);

        Staff auditor = AuthorityFixture.staff();
        grant(auditor, org.tenant(), "TENANT", null, true, "trading:read");
        grant(auditor, org.tenant(), "BOOK", org.book(), "trading:instruct");
        expect(change(stack, auditor, org, "trading:instruct"), 403, "FORBIDDEN");
        assertThat(read(stack, auditor, org, "trading:read").status()).isEqualTo(200);

        revoke(all);
        assertThatThrownBy(() -> revoke(all)).hasStackTraceContaining("an ended row of access_grant never changes");
    }

    @Test
    void staffNeedTheirSecondFactorAndFreshnessByRisk() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "TENANT", null, "catalog:write", "models:approve", "trading:read");
        var catalog = evaluation(staff.handle(), "TENANT", org.tenant(), null, "MUTATE", "catalog:write");
        assertThat(evaluate(stack, catalog).status()).isEqualTo(200);

        IdentityStack.asOwner("UPDATE session SET authenticated_at = authenticated_at - interval '6 minutes' "
                + "WHERE id = '" + staff.session() + "'");
        expect(evaluate(stack, catalog), 403, "STEP_UP_REQUIRED");
        expect(change(stack, staff, org, "models:approve"), 403, "STEP_UP_REQUIRED");
        assertThat(read(stack, staff, org, "trading:read").status()).isEqualTo(200);

        // The factor is gone: also the session that was opened before opens no staff permission.
        IdentityStack.asOwner("DELETE FROM totp_factor WHERE subject_id = '" + staff.subject() + "'");
        expect(read(stack, staff, org, "trading:read"), 403, "FORBIDDEN");
        assertThat(value("SELECT reason FROM decision WHERE subject_id = ? ORDER BY at DESC LIMIT 1", staff.subject()))
                .isEqualTo("MFA");
    }

    @Test
    void anEndedOrIdleSessionGivesNothing() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:read");
        var active = evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "READ", "trading:read");
        active.put("activity", true);

        IdentityStack.CLOCK.advance(Duration.ofMinutes(14));
        assertThat(evaluate(stack, active).status()).isEqualTo(200);
        IdentityStack.CLOCK.advance(Duration.ofMinutes(14));
        // The activity extended the idle time; a read without activity does not.
        assertThat(read(stack, staff, org, "trading:read").status()).isEqualTo(200);
        IdentityStack.CLOCK.advance(Duration.ofMinutes(2));
        expect(read(stack, staff, org, "trading:read"), 403, "SESSION_INVALID");
        assertThat(value("SELECT end_reason FROM session WHERE id = ?", staff.session()))
                .isEqualTo("IDLE");
    }

    @Test
    void aPlayerGetsTheFixedSelfServiceOfTheBookOfTheHost() {
        IdentityStack.Brand brand = IdentityStack.brand();
        IdentityStack.Brand second = IdentityStack.brand(brand.tenant(), brand.realm(), java.util.Map.of());
        String email = stack.player(brand);
        String handle = stack.session(brand, email);
        var request = body(
                "handle", handle,
                "host", brand.host(),
                "target", "experience-query",
                "required", List.of("experience:read"),
                "optional", List.of("identity:self", "account:self.read", "trading:read"),
                "scopeKind", "BOOK",
                "tenantId", brand.tenant(),
                "bookId", brand.book(),
                "accessClass", "READ");

        var issued = evaluate(stack, request);
        assertThat(issued.status()).as(issued.body().toString()).isEqualTo(200);
        // Nothing bound to an account before S03 names one, and nothing of staff.
        assertThat(issued.body().path("permissions").toString()).isEqualTo("[\"experience:read\"]");
        DelegatedContext context = AuthorityFixture.owner(stack, "experience-query")
                .verifier()
                .verify(issued.text("context"), "api-gateway", null);
        assertThat(context.principalKind()).isEqualTo(DelegatedContext.PrincipalKind.PLAYER);
        assertThat(context.assurance()).isEqualTo("L1");

        var other = new java.util.LinkedHashMap<>(request);
        other.put("bookId", second.book());
        expect(evaluate(stack, other), 404, "NOT_FOUND");
        var foreignHost = new java.util.LinkedHashMap<>(request);
        foreignHost.put("host", second.host());
        expect(evaluate(stack, foreignHost), 403, "SESSION_INVALID");
    }

    @Test
    void aStaleDirectoryDenies() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:read");
        IdentityStack.DIRECTORY.down = true;
        try {
            IdentityStack.pause(5_500);
            expect(read(stack, staff, org, "trading:read"), 503, "AUTHORITY_UNAVAILABLE");
        } finally {
            IdentityStack.DIRECTORY.down = false;
            IdentityStack.awaitDirectory();
        }
    }

    /** T305, A-STF-07: either the context is dated before the revocation and lives 10 s from then, or it is refused. */
    @Test
    void aRevocationDuringAnEvaluationIsNeverOutlived() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        UUID granted = grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        var owner = AuthorityFixture.owner(stack, "trading-operations");
        AtomicReference<Long> committed = new AtomicReference<>();
        IdentityStack.beforeSigning = () -> {
            revoke(granted);
            committed.set(IdentityStack.CLOCK.instant().getEpochSecond());
            IdentityStack.pause(1_500);
        };

        var issued = change(stack, staff, org, "trading:instruct");

        assertThat(issued.status()).as(issued.body().toString()).isEqualTo(200);
        DelegatedContext context = owner.verifier().verify(issued.text("context"), "api-gateway", binding());
        assertThat(context.issuedAt()).isLessThanOrEqualTo(committed.get());
        assertThat(context.expiresAt()).isLessThanOrEqualTo(committed.get() + 10);
        IdentityStack.beforeSigning = () -> {};
        expect(change(stack, staff, org, "trading:instruct"), 404, "NOT_FOUND");
        // 12 s after the commit nothing of it is admitted, whatever the round trip to S02 was.
        owner.advance(Duration.ofSeconds(12));
        assertThatThrownBy(() -> owner.verifier().verify(issued.text("context"), "api-gateway", binding()))
                .isInstanceOf(ContextRefused.class)
                .hasMessage("TIME");
    }

    @Test
    void concurrentRevocationAndCommandsHaveTheTwoStatedResultsOnly() throws Exception {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        UUID granted = grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        AtomicReference<Long> committed = new AtomicReference<>();

        var answers = Factor.together(8, party -> {
            if (party == 0) {
                IdentityStack.pause(20);
                revoke(granted);
                committed.set(IdentityStack.CLOCK.instant().getEpochSecond());
                return new ArrayList<IdentityStack.Response>();
            }
            List<IdentityStack.Response> mine = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                mine.add(change(stack, staff, org, "trading:instruct"));
            }
            return mine;
        });

        for (IdentityStack.Response answer :
                answers.stream().flatMap(List::stream).toList()) {
            assertThat(answer.status()).as(answer.body().toString()).isIn(200, 404);
            if (answer.status() == 200) {
                assertThat(answer.body().path("expiresAt").asLong()).isLessThanOrEqualTo(committed.get() + 10);
            }
        }
        expect(change(stack, staff, org, "trading:instruct"), 404, "NOT_FOUND");
    }

    @Test
    void publishesPublicKeysWithEpochAndTimeAndRotatesWithoutRefusals() {
        var keys = IdentityStack.call(stack.service, IdentityStack.TRADING, "GET", "/jwks", null);
        assertThat(keys.status()).isEqualTo(200);
        assertThat(keys.body().path("keys").size()).isEqualTo(2);
        keys.body().path("keys").forEach(key -> assertThat(key.has("d")).isFalse());
        assertThat(Math.abs(keys.body().path("time").asLong()
                        - IdentityStack.CLOCK.instant().toEpochMilli()))
                .isLessThan(5_000);
        assertThat(IdentityStack.call(stack.service, null, "GET", "/jwks", null).status())
                .isEqualTo(401);

        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:read");
        // An owner that read the set before the new key signs accepts it, since it was published first.
        var owner = AuthorityFixture.owner(stack, "trading-operations");
        var next = new com.ebenyra.identity.adapter.out.crypto.Es256ContextSigner(IdentityStack.SIGNING_KEYS, "k2");
        var first = read(stack, staff, org, "trading:read").text("context");
        DelegatedContext context = owner.verifier().verify(first, "api-gateway", null);
        String rotated = next.sign(new com.ebenyra.identity.application.port.ContextSigner.Claims(
                context.audience(),
                context.presenter(),
                "STAFF",
                context.subject(),
                context.sessionId(),
                "READ",
                context.permissions(),
                com.ebenyra.identity.domain.ScopeKind.BOOK,
                org.tenant(),
                org.book(),
                null,
                "L2",
                context.authTime(),
                context.decisionId(),
                context.grantVersion(),
                context.epoch(),
                context.issuedAt(),
                context.expiresAt(),
                UUID.randomUUID(),
                null,
                null,
                null));
        assertThat(owner.verifier().verify(rotated, "api-gateway", null).permissions())
                .containsExactly("trading:read");
    }

    /** T301: the catalog holds the names that the services define, and none of money or recovery. */
    @Test
    void theCatalogHoldsTheNamesOfTheServicesAndNoFinancialOne() {
        Pattern named =
                Pattern.compile("(?<![a-z.-])((?:trading|board|publications|catalog|events|markets|prices|models"
                        + "|feed|odds|experience|tenancy|stream|ticker|main-lines|invalidations):[a-z][a-z._-]*[a-z])");
        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("..", "..", "services"))) {
            for (Path file : files.filter(
                            path -> path.toString().replace('\\', '/').contains("/src/main/")
                                    && (path.toString().endsWith(".java")
                                            || path.toString().endsWith(".yml")))
                    .toList()) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    // Permissions are quoted in code and listed or quoted in configuration.
                    if (line.contains("\"") || line.strip().startsWith("- ")) {
                        Matcher match = named.matcher(line);
                        while (match.find()) {
                            used.add(match.group(1));
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Replaced by PLATFORM scope (design-closure, C3 clarification 4).
        used.remove("tenancy:platform");

        Set<String> catalog = new TreeSet<>(
                List.of(value("SELECT string_agg(name, ',') FROM permission").split(",")));
        assertThat(used).isNotEmpty();
        assertThat(catalog).containsAll(used);
        assertThat(catalog).noneMatch(name -> name.matches("(wallet|ledger|money|reconciliation|recovery-control):.*"));
    }
}
