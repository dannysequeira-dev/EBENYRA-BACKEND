package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.APPROVER;
import static com.ebenyra.identitye2e.TenancyStack.ORGANIZER;
import static com.ebenyra.identitye2e.TenancyStack.READER;
import static com.ebenyra.identitye2e.TenancyStack.accepted;
import static com.ebenyra.identitye2e.TenancyStack.body;
import static com.ebenyra.identitye2e.TenancyStack.count;
import static com.ebenyra.identitye2e.TenancyStack.ok;
import static com.ebenyra.identitye2e.TenancyStack.refused;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.identity.DerivedId;
import java.time.Duration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The security epoch: closed while the floor is not met, and nothing restored is trusted (ADR-032). */
class RecoveryIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    private static long epoch() {
        return count("SELECT epoch FROM security_epoch");
    }

    @Test
    void aStoredEpochBelowTheFloorOrMissingClosesTheServiceUntilItIsRaised() {
        var org = stack.org();
        long stored = epoch();
        try (var closed = TenancyStack.start(stored + 1)) {
            String state = TenancyStack.state();
            var command = body(null, "tenantId", TenancyStack.pair().tenant(), "name", "x");
            refused(TenancyStack.post(closed, ORGANIZER, "/tenants", command), 503, "CLOSED_MODE");
            refused(TenancyStack.get(closed, READER, "/directory"), 503, "CLOSED_MODE");
            refused(
                    TenancyStack.get(closed, READER, "/fences?book=" + org.tenant + "/" + org.book),
                    503,
                    "CLOSED_MODE");
            assertThat(TenancyStack.management(closed, "/actuator/health")).contains("UP");
            assertThat(TenancyStack.management(closed, "/actuator/prometheus"))
                    .containsPattern("ebenyra_tenancy_closed(\\{[^}]*})? 1\\.0");
            assertThat(TenancyStack.state()).isEqualTo(state);

            TenancyStack.asOwner("DELETE FROM security_epoch");
            refused(TenancyStack.post(closed, ORGANIZER, "/tenants", command), 503, "CLOSED_MODE");
            refused(stack.post(ORGANIZER, "/tenants", command), 503, "CLOSED_MODE");
            assertThat(TenancyStack.state()).isEqualTo(state);

            TenancyStack.asOwner("INSERT INTO security_epoch VALUES (1, " + (stored + 1) + ")");
            ok(TenancyStack.post(closed, ORGANIZER, "/tenants", command));
            assertThat(count("SELECT epoch FROM directory_head")).isEqualTo(stored + 1);
        }
    }

    @Test
    void aMissingFloorStopsTheStart() {
        assertThatThrownBy(() -> TenancyStack.start(0)).hasStackTraceContaining("security-epoch-floor");
    }

    @Test
    void anEpochOpeningMayTakeLongerThanTheTransactionTimeoutOfACommand() {
        stack.org().active();
        long before = epoch();
        TenancyStack.asOwner(
                "CREATE OR REPLACE FUNCTION test_slow() RETURNS trigger LANGUAGE plpgsql AS "
                        + "'BEGIN PERFORM pg_sleep(1.6); RETURN NEW; END'",
                // The first records of the new epoch are single writes, each well within the statement bound.
                "CREATE TRIGGER test_slow BEFORE INSERT ON directory_change FOR EACH ROW "
                        + "WHEN (NEW.position <= 4) EXECUTE FUNCTION test_slow()");
        long started = System.nanoTime();
        try {
            TenancyStack.asOwner("UPDATE security_epoch SET epoch = " + (before + 1));
            // A read opens the epoch: one append for each tenant, operator, brand and host, and one for the books.
            ok(stack.get(READER, "/directory"));
        } finally {
            TenancyStack.asOwner("DROP TRIGGER test_slow ON directory_change", "DROP FUNCTION test_slow()");
        }
        Duration taken = Duration.ofNanos(System.nanoTime() - started);
        assertThat(taken).isGreaterThan(Duration.ofSeconds(6));
        assertThat(count("SELECT epoch FROM directory_head")).isEqualTo(before + 1);
    }

    @Test
    void aNewEpochReseedsTheDirectoryVoidsRequestsAndWaitsForConfirmation() {
        var org = stack.org().active();
        var pending = accepted(org.requestJurisdiction("AR"));
        long before = epoch();
        long position = count("SELECT position FROM directory_head");
        long fence = org.fenceVersion();

        TenancyStack.asOwner("UPDATE security_epoch SET epoch = " + (before + 1));
        ok(stack.get(READER, "/directory/books/" + org.book));
        // The monitor or the first command opens the epoch.
        refused(stack.decide(APPROVER, pending, "APPROVE"), 409, "CHANGE_VOID");

        refused(stack.get(READER, "/directory?epoch=" + before + "&after=" + position), 409, "POSITION_EXPIRED");
        var record =
                ok(stack.get(READER, "/directory/books/" + org.book)).body().get("record");
        assertThat(record.get("state").asString()).isEqualTo("ACTIVE");
        assertThat(record.get("usableState").asString()).isEqualTo("SUSPENDED");
        assertThat(record.get("publicationState").asString()).isEqualTo("BLOCKED");
        assertThat(org.fence()).isEqualTo("BLOCKED " + (fence + 1));
        assertThat(count("SELECT epoch FROM book_fence WHERE book_id = ?", org.book))
                .isEqualTo(before + 1);
        assertThat(count(
                        "SELECT count(*) FROM directory_change WHERE epoch = ? AND record_id = ?",
                        before + 1,
                        org.tenant))
                .isOne();

        // A fact of the new epoch has an identifier of its own, also for a version that existed before.
        long version = org.bookVersion();
        ok(org.suspend());
        assertThat(TenancyStack.value(
                        "SELECT event_id::text FROM outbox_event WHERE aggregate_id = ? AND aggregate_version = ?",
                        org.book,
                        version + 1))
                .isEqualTo(DerivedId.of(
                                "tenancy-policy-fact/1",
                                "tenancy-policy",
                                org.tenant,
                                "BOOK",
                                org.book,
                                "BookSuspended",
                                version + 1,
                                before + 1)
                        .toString());

        // Confirmation takes two people: the tenant first, then the book with new attestations.
        stack.approve(accepted(org.tenantState("ACTIVE")));
        assertThat(org.fence()).startsWith("BLOCKED ");
        assertThat(org.requestActivation().text("message")).startsWith("Unmet: SCOPE_ROLLOUT_MISSING");
        ok(org.attest(TenancyStack.WORKLOADS));
        stack.approve(accepted(org.requestActivation()));
        assertThat(org.fence()).startsWith("OPEN ");
    }
}
