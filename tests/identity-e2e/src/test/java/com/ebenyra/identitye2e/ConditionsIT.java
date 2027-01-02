package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.APPROVER;
import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.WORKLOADS;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static com.ebenyra.identitye2e.TenancyStack.value;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Each activation condition on its own, at request and decision, and states that survive a suspension. */
class ConditionsIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    /** A step towards an activation. */
    private enum Step {
        OPERATOR,
        JURISDICTION,
        PRODUCTS,
        REALM,
        ROLLOUT
    }

    private static TenancyStack.Org preparedWithout(Step omitted) {
        var org = stack.org();
        ok(org.tenantState("ACTIVE"));
        if (omitted != Step.OPERATOR) {
            stack.approve(accepted(org.requestOperator(org.operator)));
        }
        if (omitted != Step.JURISDICTION) {
            stack.approve(accepted(org.requestJurisdiction("AR")));
        }
        if (omitted != Step.PRODUCTS) {
            stack.approve(accepted(org.requestProducts(Map.of("sportsbook", true))));
        }
        if (omitted != Step.REALM) {
            stack.approve(accepted(org.requestRealm(org.realm)));
        }
        if (omitted != Step.ROLLOUT) {
            ok(org.attest(WORKLOADS));
        }
        return org;
    }

    private static void unmet(TenancyStack.Org org, String message) {
        String state = TenancyStack.state();
        var response = org.requestActivation();
        refused(response, 409, "BOOK_NOT_READY");
        assertThat(response.text("message")).isEqualTo(message);
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    private static TenancyStack.Response operatorState(TenancyStack.Org org, String state, long version) {
        return stack.post(
                ORGANIZER,
                "/operators/" + org.operator + "/state",
                body(org.tenant, "state", state, "expectedVersion", version));
    }

    @Test
    void eachConditionMissingAloneRefusesTheRequestAndNamesIt() {
        Stubs.reset();
        unmet(preparedWithout(Step.OPERATOR), "Unmet: OPERATOR_NOT_ACTIVE");
        unmet(preparedWithout(Step.REALM), "Unmet: REALM_MISSING");
        unmet(preparedWithout(Step.PRODUCTS), "Unmet: NO_AVAILABLE_PRODUCT");
        unmet(
                preparedWithout(Step.ROLLOUT),
                "Unmet: SCOPE_ROLLOUT_MISSING "
                        + String.join(",", WORKLOADS.stream().sorted().toList()));

        // Without a jurisdiction the two mandatory keys of that level cannot resolve either.
        var nowhere = preparedWithout(Step.JURISDICTION);
        String message = nowhere.requestActivation().text("message");
        assertThat(message).startsWith("Unmet: JURISDICTION_MISSING").contains("POLICY_UNRESOLVED protection.");
        assertThat(message).doesNotContain("OPERATOR", "REALM", "PRODUCT", "ROLLOUT", "TENANT", "ADMINISTRATORS");
        stack.approve(accepted(nowhere.requestJurisdiction("BR")));
        assertThat(nowhere.requestActivation().text("message"))
                .startsWith("Unmet: POLICY_UNRESOLVED protection.")
                .doesNotContain("JURISDICTION_MISSING", "PRODUCT");

        var suspendedTenant = preparedWithout(null);
        ok(suspendedTenant.tenantState("SUSPENDED"));
        unmet(suspendedTenant, "Unmet: TENANT_NOT_ACTIVE");

        var suspendedOperator = preparedWithout(null);
        ok(operatorState(suspendedOperator, "SUSPENDED", 1));
        unmet(suspendedOperator, "Unmet: OPERATOR_NOT_ACTIVE");

        var unconfirmed = preparedWithout(null);
        Stubs.administrators = OptionalInt.empty();
        unmet(unconfirmed, "Unmet: ADMINISTRATORS_UNCONFIRMED");
        Stubs.reset();
    }

    private static void refusedAtDecision(Consumer<TenancyStack.Org> broken) {
        Stubs.reset();
        var org = preparedWithout(null);
        var pending = accepted(org.requestActivation());
        broken.accept(org);
        String state = TenancyStack.state();
        refused(stack.decide(APPROVER, pending, "APPROVE"), 409, "BOOK_NOT_READY");
        assertThat(TenancyStack.state()).isEqualTo(state);
        assertThat(org.bookState()).isEqualTo("DRAFT");
        Stubs.reset();
    }

    @Test
    void theConditionsAreJudgedAgainAtTheDecision() {
        refusedAtDecision(org -> ok(org.tenantState("SUSPENDED")));
        refusedAtDecision(org -> ok(operatorState(org, "SUSPENDED", 1)));
        refusedAtDecision(org -> Stubs.administrators = OptionalInt.of(1));
        refusedAtDecision(org -> Stubs.administrators = OptionalInt.empty());
        refusedAtDecision(org -> {
            Instant from = Instant.now().plusSeconds(17).truncatedTo(ChronoUnit.MICROS);
            stack.publish("BOOK:" + org.book, org.tenant, Map.of("product.sportsbook.available", "false"), from);
            TenancyStack.waitUntil(from);
        });
    }

    @Test
    void anActiveBookIsNeverMovedToAnUnresolvedState() {
        var org = stack.org().active();
        for (var refusal : Map.of(
                        "POLICY_UNRESOLVED", accepted(org.requestJurisdiction("BR")),
                        "BOOK_NOT_READY", accepted(org.requestProducts(Map.of("sportsbook", false))))
                .entrySet()) {
            String state = TenancyStack.state();
            refused(stack.decide(APPROVER, refusal.getValue(), "APPROVE"), 409, refusal.getKey());
            assertThat(TenancyStack.state()).isEqualTo(state);
        }
        assertThat(org.fence()).startsWith("OPEN ");
    }

    @Test
    void anActiveBookIsNotMovedToAnOperatorWhosePolicyWouldNotActivateIt() {
        var org = stack.org().active();
        UUID second = UUID.randomUUID();
        ok(stack.post(ORGANIZER, "/operators", body(org.tenant, "operatorId", second, "name", "Second")));
        Instant from = Instant.now().plusSeconds(17).truncatedTo(ChronoUnit.MICROS);
        stack.publish("OPERATOR:" + second, org.tenant, Map.of("product.sportsbook.available", "false"), from);
        TenancyStack.waitUntil(from);
        var pending = accepted(org.requestOperator(second));
        String state = TenancyStack.state();

        refused(stack.decide(APPROVER, pending, "APPROVE"), 409, "BOOK_NOT_READY");

        assertThat(TenancyStack.state()).isEqualTo(state);
        assertThat(org.fence()).startsWith("OPEN ");
    }

    @Test
    void aSuspensionOfTheTenantRestoresMixedStatesExactly() {
        UUID operator = UUID.randomUUID();
        List<TenancyStack.Pair> group = stack.organization(operator, 0, 1, 2);
        var active = stack.new Org(group.get(0), operator);
        var suspended = stack.new Org(group.get(1), operator);
        var draft = stack.new Org(group.get(2), operator);
        ok(active.tenantState("ACTIVE"));
        for (var org : List.of(active, suspended)) {
            stack.approve(accepted(org.requestOperator(operator)));
            stack.approve(accepted(org.requestJurisdiction("AR")));
            stack.approve(accepted(org.requestProducts(Map.of("sportsbook", true))));
            stack.approve(accepted(org.requestRealm(active.realm)));
            ok(org.attest(WORKLOADS));
            stack.approve(accepted(org.requestActivation()));
        }
        ok(suspended.suspend());
        String states = "SELECT string_agg(b.state || ' ' || f.state, ',' ORDER BY b.name) FROM book b "
                + "JOIN book_fence f ON f.book_id = b.id WHERE b.tenant_id = ?";
        String before = value(states, active.tenant);
        assertThat(before).isEqualTo("ACTIVE OPEN,SUSPENDED BLOCKED,DRAFT BLOCKED");

        ok(active.tenantState("SUSPENDED"));
        assertThat(value(states, active.tenant)).isEqualTo("ACTIVE BLOCKED,SUSPENDED BLOCKED,DRAFT BLOCKED");
        stack.approve(accepted(active.tenantState("ACTIVE")));

        assertThat(value(states, active.tenant)).isEqualTo(before);
        assertThat(draft.bookState()).isEqualTo("DRAFT");
    }
}
