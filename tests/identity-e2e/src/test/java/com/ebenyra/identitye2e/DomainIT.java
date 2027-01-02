package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static com.ebenyra.identitye2e.TenancyStack.value;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.tenancypolicy.application.DomainService;
import com.ebenyra.tenancypolicy.domain.DomainProof;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** One live binding for a host, proof, recheck and release. */
class DomainIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    private static TenancyStack.Response bind(TenancyStack.Org org, UUID id, String host) {
        return stack.post(ORGANIZER, "/domains", body(org.tenant, "domainId", id, "host", host));
    }

    private static TenancyStack.Response prove(TenancyStack.Org org, UUID id) {
        return stack.post(ORGANIZER, "/domains/" + id + "/proof", body(org.tenant));
    }

    private static String state(UUID id) {
        return value("SELECT state FROM domain_binding WHERE id = ?", id);
    }

    private static void due(UUID id) {
        TenancyStack.asOwner(
                "UPDATE domain_binding SET last_checked_at = now() - interval '2 hours' WHERE id = '" + id + "'");
    }

    @Test
    void aHostIsBoundOnceProvenRecheckedAndReleased() {
        var org = stack.org();
        var other = stack.org();
        UUID id = UUID.randomUUID();
        String name = "d" + UUID.randomUUID().toString().substring(0, 8);
        String host = name + ".example.org";

        var bound = ok(bind(org, id, name.toUpperCase(java.util.Locale.ROOT) + ".Example.ORG."));
        assertThat(bound.text("host")).isEqualTo(host);
        assertThat(bound.text("challenge")).startsWith("ebenyra-verification=");
        String held = TenancyStack.state();
        refused(bind(org, UUID.randomUUID(), host), 409, "DOMAIN_IN_USE");
        assertThat(TenancyStack.state()).isEqualTo(held);

        Stubs.LOOKUPS.put(host, DomainProof.Lookup.OUTAGE);
        refused(prove(org, id), 503, "PROOF_UNAVAILABLE");
        assertThat(TenancyStack.state()).isEqualTo(held);
        Stubs.LOOKUPS.put(host, DomainProof.Lookup.MATCH);
        assertThat(ok(prove(org, id)).text("state")).isEqualTo("VERIFIED");
        String proven = TenancyStack.state();
        refused(bind(other, UUID.randomUUID(), host), 409, "DOMAIN_IN_USE");
        assertThat(TenancyStack.state()).isEqualTo(proven);

        Stubs.LOOKUPS.put(host, DomainProof.Lookup.MISMATCH);
        due(id);
        stack.service.getBean(DomainService.class).recheck();
        assertThat(state(id)).isEqualTo("FAILING");
        assertThat(count(
                        "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND actor = 'system:domain-recheck'",
                        id))
                .isOne();

        stack.approve(accepted(stack.post(ORGANIZER, "/domains/" + id + "/release", body(org.tenant))));
        assertThat(state(id)).isEqualTo("RELEASED");
        // Cooling: another tenant waits; the former owner does not.
        String released = TenancyStack.state();
        refused(bind(other, UUID.randomUUID(), host), 409, "DOMAIN_IN_USE");
        assertThat(TenancyStack.state()).isEqualTo(released);
        ok(bind(org, UUID.randomUUID(), host));
    }

    @Test
    void unprovenClaimsOfDifferentTenantsBlockNobodyAndExpire() {
        var first = stack.org();
        var second = stack.org();
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        String host = "claim-" + one + ".example.org";
        ok(bind(first, one, host));
        ok(bind(second, two, host));

        TenancyStack.asOwner(
                "UPDATE domain_binding SET claimed_at = now() - interval '8 days' WHERE id = '" + one + "'");
        String state = TenancyStack.state();
        refused(prove(first, one), 409, "CLAIM_EXPIRED");
        assertThat(TenancyStack.state()).isEqualTo(state);
        stack.service.getBean(DomainService.class).recheck();
        assertThat(state(one)).isEqualTo("RELEASED");
        assertThat(state(two)).isEqualTo("PENDING_PROOF");

        // A claim that was never proven has no cooling period.
        var third = stack.org();
        ok(bind(third, UUID.randomUUID(), host));
        assertThat(ok(prove(second, two)).text("state")).isEqualTo("VERIFIED");
    }

    @Test
    void aBindingThatCannotBeRecheckedDoesNotStopTheOthers() {
        var org = stack.org();
        UUID broken = UUID.randomUUID();
        UUID fine = UUID.randomUUID();
        String bad = "bad-" + broken + ".example.org";
        String good = "good-" + fine + ".example.org";
        ok(bind(org, broken, bad));
        ok(bind(org, fine, good));
        ok(prove(org, broken));
        ok(prove(org, fine));
        TenancyStack.asOwner(
                "UPDATE domain_binding SET last_checked_at = now() - interval '3 hours' WHERE id = '" + broken + "'");
        due(fine);
        Stubs.BROKEN.add(bad);
        Stubs.LOOKUPS.put(good, DomainProof.Lookup.MISMATCH);
        try {
            stack.service.getBean(DomainService.class).recheck();
        } finally {
            Stubs.BROKEN.remove(bad);
        }
        assertThat(state(broken)).isEqualTo("VERIFIED");
        assertThat(state(fine)).isEqualTo("FAILING");
    }

    @Test
    void reservedAndMalformedHostsAreRefused() {
        var org = stack.org();
        String state = TenancyStack.state();
        for (String host : new String[] {"localhost", "portal.ebenyra.com", "10.0.0.1", "co.uk", "a b.example.org"}) {
            refused(bind(org, UUID.randomUUID(), host), 400, "INVALID_HOST");
        }
        assertThat(TenancyStack.state()).isEqualTo(state);
    }
}
