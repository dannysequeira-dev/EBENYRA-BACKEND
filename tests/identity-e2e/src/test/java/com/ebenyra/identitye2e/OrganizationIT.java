package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.READER;
import static com.ebenyra.identitye2e.TenancyStack.WORKLOADS;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static com.ebenyra.identitye2e.TenancyStack.value;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Organization, activation conditions, suspensions and publication fences (A-ORG, A-FNC-01 S01 part). */
class OrganizationIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    private static void refusedWithoutWriting(TenancyStack.Response response, String state, String code) {
        refused(response, 409, code);
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    @Test
    void aBookIsActivatedOnlyWhenEveryConditionIsMet() {
        Stubs.reset();
        var org = stack.org();
        String state = TenancyStack.state();
        var response = org.requestActivation();
        refusedWithoutWriting(response, state, "BOOK_NOT_READY");
        assertThat(response.text("message"))
                .contains(
                        "TENANT_NOT_ACTIVE",
                        "OPERATOR_NOT_ACTIVE",
                        "REALM_MISSING",
                        "JURISDICTION_MISSING",
                        "POLICY_UNRESOLVED",
                        "NO_AVAILABLE_PRODUCT",
                        "SCOPE_ROLLOUT_MISSING");
        assertThat(org.fence()).isEqualTo("BLOCKED 1");

        ok(org.tenantState("ACTIVE"));
        assertThat(org.requestActivation().text("message")).doesNotContain("TENANT_NOT_ACTIVE");
        stack.approve(accepted(org.requestOperator(org.operator)));
        assertThat(org.requestActivation().text("message")).doesNotContain("OPERATOR_NOT_ACTIVE");
        stack.approve(accepted(org.requestJurisdiction("AR")));
        assertThat(org.requestActivation().text("message")).doesNotContain("JURISDICTION_MISSING", "POLICY_UNRESOLVED");
        stack.approve(accepted(org.requestProducts(Map.of("casino", true))));
        // Casino is declared and no policy makes it available.
        assertThat(org.requestActivation().text("message")).contains("NO_AVAILABLE_PRODUCT");
        stack.approve(accepted(org.requestProducts(Map.of("sportsbook", true))));
        stack.approve(accepted(org.requestRealm(org.realm)));
        ok(org.attest(WORKLOADS.subList(0, WORKLOADS.size() - 1)));
        assertThat(org.requestActivation().text("message")).isEqualTo("Unmet: SCOPE_ROLLOUT_MISSING experience-query");
        ok(org.attest(List.of("experience-query")));

        Stubs.administrators = OptionalInt.of(1);
        String one = TenancyStack.state();
        refusedWithoutWriting(org.requestActivation(), one, "BOOK_NOT_READY");
        Stubs.administrators = OptionalInt.empty();
        assertThat(org.requestActivation().text("message")).isEqualTo("Unmet: ADMINISTRATORS_UNCONFIRMED");
        Stubs.reset();

        var requested = accepted(org.requestActivation());
        // Judged again at the decision: the count went down in between.
        Stubs.administrators = OptionalInt.of(1);
        String pending = TenancyStack.state();
        refusedWithoutWriting(stack.decide(TenancyStack.APPROVER, requested, "APPROVE"), pending, "BOOK_NOT_READY");
        Stubs.reset();
        stack.approve(requested);

        assertThat(org.bookState()).isEqualTo("ACTIVE");
        assertThat(org.fence()).startsWith("OPEN ");
        assertThat(count(
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'BookActivated' "
                                + "AND tenant_id = ?",
                        org.book,
                        org.tenant))
                .isOne();
        var record =
                ok(stack.get(READER, "/directory/books/" + org.book)).body().get("record");
        assertThat(record.get("usableState").asString()).isEqualTo("ACTIVE");
        assertThat(record.get("publicationState").asString()).isEqualTo("OPEN");
    }

    @Test
    void theRealmIsOneForTheTenantAndFixedAfterTheFirstActivation() {
        var org = stack.org().active();
        String state = TenancyStack.state();
        refusedWithoutWriting(org.requestRealm(UUID.randomUUID()), state, "REALM_FIXED");
    }

    @Test
    void everySuspensionBlocksTheFenceInTheSameTransactionAndRaisesItsVersion() {
        var org = stack.org().active();
        long open = org.fenceVersion();

        var suspended = ok(org.suspend());
        assertThat(suspended.text("report")).isEqualTo("SUSPENSION_REQUESTED");
        assertThat(suspended.text("liveOffers")).isEqualTo("UNKNOWN");
        assertThat(org.fence()).isEqualTo("BLOCKED " + (open + 1));
        // Suspending again voids a reactivation that was requested before.
        var pending = accepted(org.requestActivation());
        ok(org.suspend());
        assertThat(org.fenceVersion()).isEqualTo(open + 2);
        assertThat(stack.decide(TenancyStack.APPROVER, pending, "APPROVE").status())
                .isEqualTo(409);
        assertThat(org.fence()).isEqualTo("BLOCKED " + (open + 2));
        stack.approve(accepted(org.requestActivation()));
        assertThat(org.fence()).isEqualTo("OPEN " + (open + 3));

        ok(org.tenantState("SUSPENDED"));
        assertThat(org.fence()).isEqualTo("BLOCKED " + (open + 4));
        stack.approve(accepted(org.tenantState("ACTIVE")));
        assertThat(org.fence()).isEqualTo("OPEN " + (open + 5));

        ok(stack.post(
                ORGANIZER,
                "/operators/" + org.operator + "/state",
                body(org.tenant, "state", "SUSPENDED", "expectedVersion", 1)));
        assertThat(org.fence()).isEqualTo("BLOCKED " + (open + 6));
        var record =
                ok(stack.get(READER, "/directory/books/" + org.book)).body().get("record");
        assertThat(record.get("state").asString()).isEqualTo("ACTIVE");
        assertThat(record.get("usableState").asString()).isEqualTo("SUSPENDED");

        stack.approve(accepted(stack.post(
                ORGANIZER,
                "/operators/" + org.operator + "/state",
                body(org.tenant, "state", "ACTIVE", "expectedVersion", 2))));
        assertThat(org.fence()).isEqualTo("OPEN " + (open + 7));
        ok(stack.post(
                ORGANIZER,
                "/operators/" + org.operator + "/state",
                body(org.tenant, "state", "SUSPENDED", "expectedVersion", 3)));
        var fences = ok(stack.get(READER, "/fences?book=" + org.tenant + "/" + org.book));
        assertThat(fences.body().get("fences").get(0).get("state").asString()).isEqualTo("BLOCKED");
        assertThat(fences.body().get("fences").get(0).get("version").asLong()).isEqualTo(open + 8);
        // S14 names a page of books in one parameter, separated by commas.
        String pair = org.tenant + "/" + org.book;
        var paged = ok(stack.get(READER, "/fences?book=" + pair + "," + pair));
        assertThat(paged.body().get("fences")).isNotEmpty();
    }

    @Test
    void anOperatorChangeKeepsTheHistoryAndClosingAndDiscardingEndABook() {
        var org = stack.org().active();
        UUID second = UUID.randomUUID();
        ok(stack.post(ORGANIZER, "/operators", body(org.tenant, "operatorId", second, "name", "Second")));
        long before = org.fenceVersion();
        stack.approve(accepted(org.requestOperator(second)));
        assertThat(org.fenceVersion()).isEqualTo(before + 1);

        assertThat(count("SELECT count(*) FROM operator_assignment WHERE book_id = ?", org.book))
                .isEqualTo(2);
        assertThat(value(
                        "SELECT operator_id::text FROM operator_assignment WHERE book_id = ? AND valid_to IS NULL",
                        org.book))
                .isEqualTo(second.toString());
        assertThat(org.fence()).startsWith("OPEN ");

        String state = TenancyStack.state();
        refusedWithoutWriting(org.tenantState("CLOSED"), state, "BOOKS_OPEN");

        stack.approve(accepted(
                stack.post(ORGANIZER, org.path("/closure"), body(org.tenant, "expectedVersion", org.bookVersion()))));
        assertThat(org.bookState()).isEqualTo("CLOSING");
        assertThat(org.fence()).startsWith("BLOCKED ");

        var draft = stack.org();
        stack.approve(
                accepted(stack.post(ORGANIZER, draft.path("/closure"), body(draft.tenant, "expectedVersion", 1))));
        assertThat(draft.bookState()).isEqualTo("CLOSED");
    }

    @Test
    void aRepeatedKeyReplaysAndAnotherPayloadUnderItConflicts() {
        UUID tenant = TenancyStack.pair().tenant();
        var command = body(null, "tenantId", tenant, "name", "Once");

        var first = ok(stack.post(ORGANIZER, "/tenants", command));
        String state = TenancyStack.state();
        assertThat(ok(stack.post(ORGANIZER, "/tenants", command)).body()).isEqualTo(first.body());
        assertThat(TenancyStack.state()).isEqualTo(state);
        command.put("name", "Twice");
        refusedWithoutWriting(stack.post(ORGANIZER, "/tenants", command), state, "IDEMPOTENCY_CONFLICT");
        command.put("idempotencyKey", TenancyStack.key());
        refusedWithoutWriting(stack.post(ORGANIZER, "/tenants", command), state, "ALREADY_EXISTS");
    }

    @Test
    void aStaleVersionIsRefusedAndACapitalPoolHoldsNoMoney() {
        var org = stack.org();
        ok(org.tenantState("ACTIVE"));
        String state = TenancyStack.state();
        refusedWithoutWriting(
                stack.post(
                        ORGANIZER,
                        org.path("/operator"),
                        body(org.tenant, "operatorId", org.operator, "expectedVersion", 9)),
                state,
                "STALE_VERSION");

        ok(stack.post(
                ORGANIZER, "/capital-pools", body(org.tenant, "capitalPoolId", UUID.randomUUID(), "name", "Pool")));
        assertThat(value("SELECT string_agg(column_name, ',' ORDER BY column_name) FROM information_schema.columns "
                        + "WHERE table_name = 'capital_pool'"))
                .isEqualTo("id,name,tenant_id");

        var withFloat = body(org.tenant, "capitalPoolId", UUID.randomUUID(), "name", "Pool", "balance", 10);
        refused(stack.post(ORGANIZER, "/capital-pools", withFloat), 400, "INVALID_REQUEST");
    }
}
