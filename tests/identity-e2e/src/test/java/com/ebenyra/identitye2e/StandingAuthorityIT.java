package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.AuthorityFixture.binding;
import static com.ebenyra.identitye2e.AuthorityFixture.change;
import static com.ebenyra.identitye2e.AuthorityFixture.grant;
import static com.ebenyra.identitye2e.AuthorityFixture.revoke;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.identitye2e.AuthorityFixture.Org;
import com.ebenyra.identitye2e.AuthorityFixture.Staff;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** T306: standing authority and session checks, with "no" and "no answer" kept apart. */
class StandingAuthorityIT {

    private static IdentityStack stack;

    @BeforeAll
    static void start() {
        stack = IdentityStack.shared();
        IdentityStack.awaitDirectory();
    }

    /** What a service learns from a context: the references of the person in the tenant. */
    private static DelegatedContext context(Staff staff, Org org) {
        var issued = change(stack, staff, org, "trading:instruct");
        assertThat(issued.status()).as(issued.body().toString()).isEqualTo(200);
        return AuthorityFixture.owner(stack, "trading-operations")
                .verifier()
                .verify(issued.text("context"), "api-gateway", binding());
    }

    private static IdentityStack.Response ask(
            String scope, UUID tenant, UUID book, Object subject, String... permissions) {
        return IdentityStack.call(
                stack.service,
                IdentityStack.TRADING,
                "POST",
                "/standing-authority",
                body(
                        "scopeKind", scope,
                        "tenantId", tenant,
                        "bookId", book,
                        "subject", subject,
                        "permissions", List.of(permissions)));
    }

    private static void answers(IdentityStack.Response response, String status, String reason) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        assertThat(response.text("status")).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("reason")).isEqualTo(reason);
        assertThat(response.text("decisionId")).isNotEmpty();
    }

    private static String checked(DelegatedContext context, Org org, String scope) {
        var response = IdentityStack.call(
                stack.service,
                IdentityStack.TRADING,
                "POST",
                "/session-checks",
                Map.of(
                        "items",
                        List.of(body(
                                "sessionId", context.sessionId(),
                                "scopeKind", scope,
                                "tenantId", org.tenant(),
                                "bookId", "BOOK".equals(scope) ? org.book() : null,
                                "permissions", List.of("trading:instruct")))));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response.body().path("results").path(0).asString("");
    }

    @Test
    void answersByTheStatedTableForAPersonWhoIsSignedOut() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        UUID granted = grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        UUID actor = UUID.fromString(context(staff, org).subject());
        IdentityStack.asOwner(
                "UPDATE session SET ended_at = now(), end_reason = 'SIGNED_OUT' WHERE id = '" + staff.session() + "'");
        Runnable authorized =
                () -> answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"), "AUTHORIZED", "");

        authorized.run();
        answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:publish"), "DENIED", "NOT_HELD");
        // The global identifier is not a reference of the tenant, and nothing ambiguous is decided.
        answers(
                ask("BOOK", org.tenant(), org.book(), staff.subject(), "trading:instruct"),
                "UNKNOWN",
                "SUBJECT_UNKNOWN");
        answers(ask("BOOK", org.tenant(), null, actor, "trading:instruct"), "UNKNOWN", "AMBIGUOUS");
        answers(ask("TENANT", org.tenant(), null, actor, "trading:instruct"), "UNKNOWN", "AMBIGUOUS");
        answers(ask("BOOK", org.tenant(), UUID.randomUUID(), actor, "trading:instruct"), "DENIED", "SCOPE_UNKNOWN");

        String state = "UPDATE subject SET state = '%s' WHERE id = '" + staff.subject() + "'";
        IdentityStack.asOwner(state.formatted("RECOVERY_HOLD"));
        answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"), "UNKNOWN", "RECOVERY_HOLD");
        IdentityStack.asOwner(state.formatted("LOCKED"));
        answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"), "DENIED", "SUBJECT_LOCKED");
        IdentityStack.asOwner(state.formatted("ACTIVE"));

        AuthorityFixture.book(org.tenant(), org.book(), org.operator(), "SUSPENDED");
        IdentityStack.awaitDirectory();
        answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"), "DENIED", "STATE");
        AuthorityFixture.book(org.tenant(), org.book(), org.operator(), "ACTIVE");
        IdentityStack.awaitDirectory();

        String confirmation = "UPDATE access_grant SET confirmed = %s WHERE id = '" + granted + "'";
        IdentityStack.asOwner(confirmation.formatted("false"));
        answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"), "DENIED", "UNCONFIRMED");
        IdentityStack.asOwner(confirmation.formatted("true"));
        authorized.run();
        revoke(granted);
        answers(ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"), "DENIED", "NOT_HELD");

        // A workload asks about its own permissions only.
        assertThat(ask("BOOK", org.tenant(), org.book(), actor, "board:withdraw")
                        .status())
                .isEqualTo(403);
        assertThat(IdentityStack.count(
                        "SELECT count(*) FROM decision WHERE kind = 'STANDING' AND subject_id = ?", staff.subject()))
                .isPositive();
    }

    @Test
    void noAnswerIsUnknownAndNeverDenied() {
        Org org = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        DelegatedContext context = context(staff, org);
        UUID actor = UUID.fromString(context.subject());
        grant(staff, org.tenant(), "TENANT", null, "events:write");
        answers(ask("TENANT", org.tenant(), null, actor, "events:write"), "AUTHORIZED", "");
        IdentityStack.DIRECTORY.put("TENANT", org.tenant(), Map.of("state", "ACTIVE", "confirmedEpoch", "0"));
        IdentityStack.awaitDirectory();
        answers(ask("TENANT", org.tenant(), null, actor, "events:write"), "UNKNOWN", "UNCONFIRMED_SCOPE");
        IdentityStack.DIRECTORY.down = true;
        try {
            IdentityStack.pause(5_500);
            answers(
                    ask("BOOK", org.tenant(), org.book(), actor, "trading:instruct"),
                    "UNKNOWN",
                    "AUTHORITY_UNAVAILABLE");
            assertThat(checked(context, org, "BOOK")).isEqualTo("UNKNOWN");
        } finally {
            IdentityStack.DIRECTORY.down = false;
            IdentityStack.awaitDirectory();
        }
    }

    @Test
    void aSessionCheckFollowsTheSessionAndTheAuthority() {
        Org org = AuthorityFixture.org();
        Org other = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        UUID granted = grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        DelegatedContext context = context(staff, org);

        assertThat(checked(context, org, "BOOK")).isEqualTo("VALID");
        // The reference belongs to its tenant, and the global identifier of the session is none.
        assertThat(checked(context, other, "BOOK")).isEqualTo("INVALID");
        var global = new DelegatedContext(
                context.audience(),
                context.presenter(),
                context.principalKind(),
                context.subject(),
                staff.session(),
                context.accessClass(),
                context.permissions(),
                context.scope(),
                null,
                context.assurance(),
                context.authTime(),
                context.decisionId(),
                context.grantVersion(),
                context.epoch(),
                context.issuedAt(),
                context.expiresAt(),
                context.id(),
                context.binding());
        assertThat(checked(global, org, "BOOK")).isEqualTo("INVALID");
        revoke(granted);
        assertThat(checked(context, org, "BOOK")).isEqualTo("INVALID");
        grant(staff, org.tenant(), "BOOK", org.book(), "trading:instruct");
        assertThat(checked(context, org, "BOOK")).isEqualTo("VALID");
        IdentityStack.asOwner(
                "UPDATE session SET ended_at = now(), end_reason = 'SIGNED_OUT' WHERE id = '" + staff.session() + "'");
        assertThat(checked(context, org, "BOOK")).isEqualTo("INVALID");

        var many = java.util.Collections.nCopies(
                201, body("sessionId", staff.session(), "permissions", List.of("trading:instruct")));
        assertThat(IdentityStack.call(
                                stack.service, IdentityStack.TRADING, "POST", "/session-checks", Map.of("items", many))
                        .code())
                .isEqualTo("SESSION_CHECK_INVALID");
    }
}
