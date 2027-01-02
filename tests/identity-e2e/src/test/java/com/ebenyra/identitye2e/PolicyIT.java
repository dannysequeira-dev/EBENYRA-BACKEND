package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Publication lead time, withdrawal, history, widening and the bound of one publication (A-POL-01, F012-04/05). */
class PolicyIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    private static TenancyStack.Response effective(TenancyStack.Org org, Instant at) {
        return ok(stack.get(
                ORGANIZER,
                "/policies/effective?tenantId=" + org.tenant + "&bookId=" + org.book
                        + (at == null ? "" : "&at=" + at)));
    }

    private static int draft(TenancyStack.Org org, String bundle, Map<String, String> values) {
        return Integer.parseInt(
                ok(stack.post(ORGANIZER, "/policies/" + bundle + "/versions", body(org.tenant, "values", values)))
                        .text("number"));
    }

    @Test
    void aPublicationTakesEffectLaterAndOnlyAFutureOneIsWithdrawn() {
        var org = stack.org().active();
        String bundle = "BOOK:" + org.book;
        int number = draft(org, bundle, Map.of("session.max-idle-minutes", "10"));

        String state = TenancyStack.state();
        refused(stack.submit(bundle, org.tenant, number, Instant.now().plusSeconds(5)), 409, "EFFECTIVE_TIME_IN_PAST");
        assertThat(TenancyStack.state()).isEqualTo(state);

        Instant first = Instant.now().plusSeconds(17).truncatedTo(ChronoUnit.MICROS);
        stack.approve(accepted(stack.submit(bundle, org.tenant, number, first)));
        Instant later = first.plusSeconds(3600);
        int second = draft(org, bundle, Map.of("session.max-idle-minutes", "5"));
        stack.approve(accepted(stack.submit(bundle, org.tenant, second, later)));

        assertThat(effective(org, null)
                        .body()
                        .get("values")
                        .get("session.max-idle-minutes")
                        .asString())
                .isEqualTo("30");
        assertThat(effective(org, first)
                        .body()
                        .get("values")
                        .get("session.max-idle-minutes")
                        .asString())
                .isEqualTo("10");
        var record = ok(stack.get(TenancyStack.READER, "/directory/books/" + org.book))
                .body()
                .get("record");
        assertThat(record.get("schedule.0.from").asString()).isEqualTo(first.toString());
        assertThat(record.get("schedule.1.from").asString()).isEqualTo(later.toString());

        ok(stack.post(ORGANIZER, "/policies/" + bundle + "/versions/" + second + "/withdrawal", body(org.tenant)));
        assertThat(effective(org, later)
                        .body()
                        .get("values")
                        .get("session.max-idle-minutes")
                        .asString())
                .isEqualTo("10");

        TenancyStack.waitUntil(first);
        String effective = TenancyStack.state();
        refused(
                stack.post(ORGANIZER, "/policies/" + bundle + "/versions/" + number + "/withdrawal", body(org.tenant)),
                409,
                "EFFECTIVE_TIME_IN_PAST");
        assertThat(TenancyStack.state()).isEqualTo(effective);
        assertThat(effective(org, null)
                        .body()
                        .get("values")
                        .get("session.max-idle-minutes")
                        .asString())
                .isEqualTo("10");
        // The history keeps the withdrawn publication.
        assertThat(count("SELECT count(*) FROM policy_publication WHERE bundle_key = ?", bundle))
                .isEqualTo(3);
        assertThat(count(
                        "SELECT count(*) FROM outbox_event WHERE event_type = 'PolicyPublicationWithdrawn' "
                                + "AND tenant_id = ?",
                        org.tenant))
                .isOne();
    }

    @Test
    void aLowerLevelThatWouldWidenIsRefusedAtSubmission() {
        var org = stack.org().active();
        String bundle = "TENANT:" + org.tenant;
        int number = draft(org, bundle, Map.of("session.max-idle-minutes", "600"));
        String state = TenancyStack.state();

        refused(
                stack.submit(bundle, org.tenant, number, Instant.now().plusSeconds(60)),
                409,
                "POLICY_WIDENS_PROTECTION");
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    @Test
    void unknownKeysValuesAndLevelsAreRefused() {
        var org = stack.org();
        String bundle = "BOOK:" + org.book;
        String state = TenancyStack.state();
        for (var refusal : Map.of(
                        "UNKNOWN_POLICY_KEY", Map.of("auth.invented", "true"),
                        "INVALID_POLICY_VALUE", Map.of("auth.player-mfa-required", "yes"),
                        "KEY_NOT_ALLOWED_AT_LEVEL", Map.of("protection.kyc-policy-ref", "x"))
                .entrySet()) {
            refused(
                    stack.post(
                            ORGANIZER,
                            "/policies/" + bundle + "/versions",
                            body(org.tenant, "values", refusal.getValue())),
                    400,
                    refusal.getKey());
        }
        assertThat(TenancyStack.state()).isEqualTo(state);
    }

    @Test
    void aBookBoundToAJurisdictionWithoutPolicyStaysUnresolved() {
        var org = stack.org();
        ok(org.tenantState("ACTIVE"));
        stack.approve(accepted(org.requestJurisdiction("BR")));

        var policy = effective(org, null).body();
        assertThat(policy.get("unresolved").toString())
                .contains("protection.kyc-policy-ref", "protection.protection-policy-ref");
        assertThat(org.requestActivation().text("message")).contains("POLICY_UNRESOLVED protection.");
    }

    @Test
    void onePublicationRewritesAtMostFiveHundredBooks() {
        var org = stack.org();
        TenancyStack.asOwner(
                "INSERT INTO book (id, tenant_id, name, state, version, confirmed_epoch) "
                        + "SELECT md5('bulk' || n || '" + org.tenant + "')::uuid, '" + org.tenant
                        + "', 'bulk', 'DRAFT', 1, 1 FROM generate_series(1, 500) n",
                "INSERT INTO book_fence (book_id, tenant_id, epoch, version, state) "
                        + "SELECT id, tenant_id, 1, 1, 'BLOCKED' FROM book WHERE tenant_id = '" + org.tenant
                        + "' AND name = 'bulk'");
        try {
            String bundle = "TENANT:" + org.tenant;
            int number = draft(org, bundle, Map.of("session.max-idle-minutes", "10"));
            var requested = accepted(
                    stack.submit(bundle, org.tenant, number, Instant.now().plusSeconds(60)));
            String state = TenancyStack.state();
            refused(stack.decide(TenancyStack.APPROVER, requested, "APPROVE"), 409, "TOO_MANY_BOOKS");
            assertThat(TenancyStack.state()).isEqualTo(state);
        } finally {
            TenancyStack.asOwner(
                    "ALTER TABLE book_fence DISABLE TRIGGER book_fence_keep",
                    "DELETE FROM book_fence WHERE tenant_id = '" + org.tenant + "' AND book_id <> '" + org.book + "'",
                    "ALTER TABLE book_fence ENABLE TRIGGER book_fence_keep",
                    "ALTER TABLE book DISABLE TRIGGER book_keep",
                    "DELETE FROM book WHERE tenant_id = '" + org.tenant + "' AND name = 'bulk'",
                    "ALTER TABLE book ENABLE TRIGGER book_keep");
        }
    }
}
