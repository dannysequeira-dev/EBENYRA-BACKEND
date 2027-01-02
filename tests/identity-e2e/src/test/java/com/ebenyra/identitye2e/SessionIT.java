package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.CLOCK;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Limits, sign-out, bindings and the staleness of the directory (A-AUT-11, A-ORG-11 part of S02). */
class SessionIT {

    private final IdentityStack stack = IdentityStack.shared();

    private void advance(int minutes) {
        CLOCK.advance(Duration.ofMinutes(minutes));
    }

    private int status(IdentityStack.Brand brand, String handle, boolean activity) {
        return stack.current(brand, handle, activity).status();
    }

    @Test
    void idleAndAbsoluteLimitsEndAPlayerSession() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String idle = stack.session(brand, email);
        String active = stack.session(brand, email);

        advance(29);
        assertThat(status(brand, active, true)).isEqualTo(200);
        // A background read extends nothing.
        assertThat(status(brand, idle, false)).isEqualTo(200);
        advance(2);
        assertThat(status(brand, idle, false)).isEqualTo(403);
        assertThat(status(brand, active, true)).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM session WHERE end_reason = 'IDLE'"))
                .isPositive();

        for (int i = 0; i < 27; i++) {
            advance(26);
            if (i < 25) {
                assertThat(status(brand, active, true)).as("after %s steps", i).isEqualTo(200);
            }
        }
        assertThat(status(brand, active, true)).isEqualTo(403);
        assertThat(count(
                        "SELECT count(*) FROM session WHERE subject_id = ? AND end_reason = 'ABSOLUTE_LIMIT'",
                        UUID.fromString(subjectOf(email))))
                .isOne();
    }

    @Test
    void policyOnlyShortensAlsoAnOpenSession() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String handle = stack.session(brand, email);
        IdentityStack.publishBook(brand, Map.of("policy.value.session.max-idle-minutes", "5"));
        IdentityStack.awaitDirectory();
        advance(6);
        assertThat(status(brand, handle, false)).isEqualTo(403);
    }

    @Test
    void aStaffSessionIsHeldToItsOwnCeilingsAndAPasswordOpensNone() {
        String handle = StaffFixture.session(Duration.ZERO);
        advance(14);
        assertThat(status(null, handle, true)).isEqualTo(200);
        advance(16);
        assertThat(status(null, handle, false)).isEqualTo(403);
        String email = StaffFixture.subject();
        var refused = stack.signIn(null, email, IdentityStack.PASSWORD);
        assertThat(refused.status()).isEqualTo(403);
        assertThat(count("SELECT count(*) FROM session WHERE subject_id = ?", UUID.fromString(subjectOf(email))))
                .isZero();
    }

    @Test
    void aPersonListsAndEndsOnlyTheOwnSessions() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String stranger = stack.player(brand);
        String one = stack.session(brand, email);
        String two = stack.session(brand, email);
        String three = stack.session(brand, email);
        String theirs = stack.session(brand, stranger);

        var list = stack.post("/sessions/list", body("handle", one, "host", brand.host()));
        assertThat(list.body()).hasSize(3);
        String theirId = stack.current(brand, theirs, false).text("sessionId");
        assertThat(stack.post("/sessions/end", body("handle", one, "host", brand.host(), "sessionId", theirId))
                        .body()
                        .path("ended")
                        .asInt(-1))
                .isZero();
        assertThat(status(brand, theirs, false)).isEqualTo(200);

        String twoId = stack.current(brand, two, false).text("sessionId");
        stack.post("/sessions/end", body("handle", one, "host", brand.host(), "sessionId", twoId));
        assertThat(status(brand, two, false)).isEqualTo(403);
        stack.post("/sessions/sign-out", body("handle", one, "host", brand.host()));
        assertThat(status(brand, one, false)).isEqualTo(403);
        assertThat(status(brand, three, false)).isEqualTo(200);
        stack.session(brand, email);
        assertThat(stack.post("/sessions/sign-out-all", body("handle", three, "host", brand.host()))
                        .body()
                        .path("ended")
                        .asInt())
                .isEqualTo(2);
        assertThat(status(brand, three, false)).isEqualTo(403);
        assertThat(status(brand, theirs, false)).isEqualTo(200);
    }

    @Test
    void aPlayerSessionWorksOnlyAtItsHostAndEndsWithTheBinding() {
        var brand = IdentityStack.brand();
        var sibling = IdentityStack.brand(brand.tenant(), brand.realm(), Map.of());
        String email = stack.player(brand);
        String handle = stack.session(brand, email);

        assertThat(status(sibling, handle, false)).isEqualTo(403);
        assertThat(status(null, handle, false)).isEqualTo(403);
        assertThat(status(brand, handle, false)).isEqualTo(200);

        IdentityStack.publishDomain(brand, "SUSPENDED");
        IdentityStack.awaitDirectory();
        assertThat(status(brand, handle, false)).isEqualTo(403);
        IdentityStack.publishDomain(brand, "VERIFIED");
        IdentityStack.awaitDirectory();
        assertThat(status(brand, handle, false)).isEqualTo(403);
    }

    @Test
    void aStaleDirectoryDeniesAndEndsNothing() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String handle = stack.session(brand, email);
        String second = stack.player(brand);
        String other = stack.session(brand, second);
        String third = stack.session(brand, second);
        String fourth = stack.session(brand, second);
        IdentityStack.DIRECTORY.down = true;
        try {
            IdentityStack.pause(5_600);
            assertThat(stack.current(brand, handle, false).code()).isEqualTo("AUTHORITY_UNAVAILABLE");
            assertThat(stack.signIn(brand, email, IdentityStack.PASSWORD).code())
                    .isEqualTo("AUTHORITY_UNAVAILABLE");
            // Ending needs no directory; a wrong host ends nothing.
            assertThat(stack.post("/sessions/sign-out", body("handle", other, "host", "other.synthetic.test"))
                            .code())
                    .isEqualTo("SESSION_INVALID");
            String otherId =
                    IdentityStack.value("SELECT id FROM session WHERE handle_digest = ?", TenancyStack.sha(other));
            assertThat(stack.post("/sessions/end", body("handle", third, "host", brand.host(), "sessionId", otherId))
                            .body()
                            .path("ended")
                            .asInt())
                    .isEqualTo(1);
            assertThat(stack.post("/sessions/sign-out", body("handle", third, "host", brand.host()))
                            .status())
                    .isEqualTo(200);
            assertThat(stack.post("/sessions/sign-out-all", body("handle", fourth, "host", brand.host()))
                            .status())
                    .isEqualTo(200);
        } finally {
            IdentityStack.DIRECTORY.down = false;
        }
        IdentityStack.awaitDirectory();
        assertThat(status(brand, handle, false)).isEqualTo(200);
    }
}
