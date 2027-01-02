package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.APPROVER;
import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * Races, in both orders, made repeatable: the test holds the directory head, the first command takes its locks and
 * stops there, the second one stops on a lock of the first, and then the test lets go.
 */
class RaceIT {

    private static final String HEAD = "SELECT 1 FROM directory_head FOR UPDATE";

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    record Both(TenancyStack.Response first, TenancyStack.Response second) {}

    static Both inOrder(Supplier<TenancyStack.Response> first, Supplier<TenancyStack.Response> second) {
        CompletableFuture<TenancyStack.Response> one;
        CompletableFuture<TenancyStack.Response> two;
        try (var _ = new TenancyStack.Held(HEAD)) {
            one = CompletableFuture.supplyAsync(first);
            awaitBlocked(1, one);
            two = CompletableFuture.supplyAsync(second);
            TenancyStack.awaitBlocked(2);
        }
        return new Both(one.join(), two.join());
    }

    private static void awaitBlocked(int sessions, CompletableFuture<TenancyStack.Response> command) {
        try {
            TenancyStack.awaitBlocked(sessions);
        } catch (AssertionError e) {
            throw new AssertionError("first command: " + command.getNow(null), e);
        }
    }

    static Supplier<TenancyStack.Response> decision(TenancyStack.Response requested) {
        // PublicationIT uses these helpers without the set-up of this class.
        return () -> TenancyStack.shared().decide(APPROVER, requested, "APPROVE");
    }

    private static Supplier<TenancyStack.Response> operatorSuspension(TenancyStack.Org org) {
        var command = body(org.tenant, "state", "SUSPENDED", "expectedVersion", 1);
        return () -> stack.post(ORGANIZER, "/operators/" + org.operator + "/state", command);
    }

    private static Supplier<TenancyStack.Response> tenantSuspension(TenancyStack.Org org) {
        var command = body(null, "state", "SUSPENDED", "expectedVersion", 2);
        return () -> stack.post(ORGANIZER, "/tenants/" + org.tenant + "/state", command);
    }

    private static Supplier<TenancyStack.Response> bookSuspension(TenancyStack.Org org) {
        var command = body(org.tenant);
        return () -> stack.post(ORGANIZER, org.path("/suspension"), command);
    }

    /** A suspended book whose reactivation waits for its second person. */
    private static TenancyStack.Response pendingReactivation(TenancyStack.Org org) {
        ok(org.suspend());
        return accepted(org.requestActivation());
    }

    @Test
    void activationThenTenantSuspensionEndsSuspended() {
        var org = stack.org().active();
        var pending = pendingReactivation(org);
        long version = org.fenceVersion();

        var both = inOrder(decision(pending), tenantSuspension(org));

        ok(both.first());
        ok(both.second());
        assertThat(org.fence()).isEqualTo("BLOCKED " + (version + 2));
    }

    @RepeatedTest(3)
    void tenantSuspensionThenActivationActivatesNothing() {
        var org = stack.org().active();
        var pending = pendingReactivation(org);
        long version = org.fenceVersion();

        var both = inOrder(tenantSuspension(org), decision(pending));

        ok(both.first());
        refused(both.second(), 409, "BOOK_NOT_READY");
        assertThat(org.bookState()).isEqualTo("SUSPENDED");
        assertThat(org.fence()).isEqualTo("BLOCKED " + (version + 1));
        assertThat(count(
                        "SELECT count(*) FROM change_decision WHERE change_id = ?",
                        UUID.fromString(pending.text("changeId"))))
                .isZero();
    }

    @RepeatedTest(3)
    void activationAndOperatorSuspensionAreSerializedInBothOrders() {
        var first = stack.org().active();
        var pending = pendingReactivation(first);
        var both = inOrder(decision(pending), operatorSuspension(first));
        ok(both.first());
        ok(both.second());
        assertThat(first.fence()).startsWith("BLOCKED ");

        var second = stack.org().active();
        var waiting = pendingReactivation(second);
        var reversed = inOrder(operatorSuspension(second), decision(waiting));
        ok(reversed.first());
        refused(reversed.second(), 409, "BOOK_NOT_READY");
        assertThat(second.bookState()).isEqualTo("SUSPENDED");
        assertThat(second.fence()).startsWith("BLOCKED ");
    }

    @Test
    void activationAndBookSuspensionAreSerializedInBothOrders() {
        var org = stack.org().active();
        var pending = pendingReactivation(org);
        var both = inOrder(decision(pending), bookSuspension(org));
        ok(both.first());
        ok(both.second());
        assertThat(org.bookState()).isEqualTo("SUSPENDED");
        assertThat(org.fence()).startsWith("BLOCKED ");

        // The other order: the suspension of an active book waits for nothing, then the stale activation is refused.
        var other = stack.org().active();
        var reactivate = pendingReactivation(other);
        stack.approve(reactivate);
        var repeat = bookSuspension(other);
        ok(repeat.get());
        String state = TenancyStack.state();
        refused(stack.decide(APPROVER, reactivate, "APPROVE"), 409, "CHANGE_DECIDED");
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    @Test
    void anOperatorChangeThatCommitsFirstMakesTheActivationStartOverAndRefuse() {
        var org = stack.org().ready();
        UUID second = UUID.randomUUID();
        ok(stack.post(ORGANIZER, "/operators", body(org.tenant, "operatorId", second, "name", "Second")));
        var activation = accepted(org.requestActivation());
        var change = accepted(org.requestOperator(second));

        var both = inOrder(decision(change), decision(activation));

        ok(both.first());
        refused(both.second(), 409, "STALE_VERSION");
        assertThat(org.bookState()).isEqualTo("DRAFT");
        assertThat(org.fence()).startsWith("BLOCKED ");
    }

    @Test
    void anActivationThatCommitsFirstMakesTheOperatorChangeStale() {
        var org = stack.org().ready();
        UUID second = UUID.randomUUID();
        ok(stack.post(ORGANIZER, "/operators", body(org.tenant, "operatorId", second, "name", "Second")));
        var activation = accepted(org.requestActivation());
        var change = accepted(org.requestOperator(second));

        var both = inOrder(decision(activation), decision(change));

        ok(both.first());
        refused(both.second(), 409, "STALE_VERSION");
        assertThat(org.bookState()).isEqualTo("ACTIVE");
    }

    @Test
    void activationAndTheFirstPublicationOfABundleBothReachTheDirectory() {
        for (boolean activationFirst : new boolean[] {true, false}) {
            var org = stack.org().ready();
            String bundle = "BOOK:" + org.book;
            int number = Integer.parseInt(ok(stack.post(
                            ORGANIZER,
                            "/policies/" + bundle + "/versions",
                            body(org.tenant, "values", Map.of("session.max-idle-minutes", "10"))))
                    .text("number"));
            Instant from = Instant.now().plusSeconds(60);
            var publication = accepted(stack.submit(bundle, org.tenant, number, from));
            var activation = accepted(org.requestActivation());

            var both = activationFirst
                    ? inOrder(decision(activation), decision(publication))
                    : inOrder(decision(publication), decision(activation));

            ok(both.first());
            ok(both.second());
            var record = ok(stack.get(TenancyStack.READER, "/directory/books/" + org.book))
                    .body()
                    .get("record");
            assertThat(record.get("usableState").asString()).isEqualTo("ACTIVE");
            assertThat(record.get("schedule.0.policy.value.session.max-idle-minutes") != null
                            || record.get("schedule.0.value.session.max-idle-minutes") != null)
                    .as(record.toString())
                    .isTrue();
        }
    }

    @Test
    void twoVerificationsOfOneHostLeaveOne() {
        var one = stack.org();
        var two = stack.org();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        String host = "race-" + firstId + ".example.org";
        ok(stack.post(ORGANIZER, "/domains", body(one.tenant, "domainId", firstId, "host", host)));
        ok(stack.post(ORGANIZER, "/domains", body(two.tenant, "domainId", secondId, "host", host)));
        var first = body(one.tenant);
        var second = body(two.tenant);

        var both = inOrder(
                () -> stack.post(ORGANIZER, "/domains/" + firstId + "/proof", first),
                () -> stack.post(ORGANIZER, "/domains/" + secondId + "/proof", second));

        ok(both.first());
        refused(both.second(), 409, "DOMAIN_IN_USE");
        assertThat(count("SELECT count(*) FROM domain_binding WHERE host = ? AND state = 'VERIFIED'", host))
                .isOne();
    }
}
