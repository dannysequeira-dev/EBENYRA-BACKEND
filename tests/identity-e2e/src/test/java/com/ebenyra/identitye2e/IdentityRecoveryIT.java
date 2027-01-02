package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.tenancypolicy.domain.Canonical;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** Locks against recovery, the security epoch, closed mode and the database guards (A-AUT-19, A-REC-01, 08). */
class IdentityRecoveryIT {

    private final IdentityStack stack = IdentityStack.shared();

    @Test
    void aLockedOrDisabledSubjectGetsTheUsualAnswerAndNothingChanges() {
        var brand = IdentityStack.brand();
        for (String state : new String[] {"LOCKED", "DISABLED", "RECOVERY_HOLD"}) {
            String email = stack.player(brand);
            String session = stack.session(brand, email);
            stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
            String before = mail(email, "RECOVER", 0).token();
            UUID subject = UUID.fromString(subjectOf(email));
            IdentityStack.asOwner("UPDATE subject SET state = '" + state + "' WHERE id = '" + subject + "'");

            var answer = stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
            assertThat(answer.status()).isEqualTo(202);
            assertThat(answer.text("status")).isEqualTo("ACCEPTED");
            assertThat(stack.post(
                                    "/recoveries/completions",
                                    body("host", brand.host(), "token", before, "password", "an attempted new phrase"))
                            .code())
                    .isEqualTo("TOKEN_INVALID");
            assertThat(stack.signIn(brand, email, IdentityStack.PASSWORD).status())
                    .isEqualTo(403);
            assertThat(stack.current(brand, session, false).status()).isEqualTo(403);
            assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", subject))
                    .isEqualTo(state);
            IdentityStack.pause(200);
            assertThat(IdentityStack.MAILBOX.stream()
                            .filter(m -> m.recipient().equals(email) && m.kind().equals("RECOVER")))
                    .hasSize(1);
        }
    }

    @Test
    void theDatabaseKeepsAuditFactsAndTheEpochFromTheRuntimeRole() {
        var brand = IdentityStack.brand();
        // A live session: only an ended one may be removed.
        stack.session(brand, stack.player(brand));
        for (String statement : new String[] {
            "UPDATE security_epoch SET epoch = 9",
            "UPDATE security_epoch SET id = 1",
            "UPDATE auth_audit SET outcome = 'DONE'",
            "DELETE FROM auth_audit",
            "DELETE FROM fact",
            "DELETE FROM session",
            "UPDATE realm SET tenant_id = gen_random_uuid()",
            "CREATE TABLE shadow (id int)"
        }) {
            assertThatThrownBy(() -> IdentityStack.as("app", statement))
                    .as(statement)
                    .isInstanceOf(SQLException.class);
        }
    }

    /** The encodings of producer and reader are the same (F012-06). */
    @Test
    void theDirectoryEncodingOfS02IsThatOfS01() {
        Map<String, String> record = Map.of("state", "ACTIVE", "name", "Ünïcode \uD83D\uDE00", "value.0", "");
        String origin = Canonical.origin(7);
        assertThat(com.ebenyra.identity.domain.Canonical.origin(7)).isEqualTo(origin);
        assertThat(com.ebenyra.identity.domain.Canonical.chain(origin, 7, 1, "BOOK", "id", record))
                .isEqualTo(Canonical.chain(origin, 7, 1, "BOOK", "id", record));
    }

    /**
     * A restored database: the operator raises the floor first. The last test of the suite raises the epoch, so it puts
     * every other session of the shared database out of use; it opens its own service.
     */
    @Test
    void aNewEpochVoidsSessionsAndTokensAndHoldsSubjects() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
        String token = mail(email, "RECOVER", 0).token();
        String pending = email();
        stack.register(brand, pending);
        String verification = mail(pending, "VERIFY", 0).token();
        long epoch = count("SELECT epoch FROM security_epoch");

        try (ConfigurableApplicationContext restored = IdentityStack.start(epoch + 1)) {
            // The stored epoch is below the floor: closed.
            assertThat(IdentityStack.call(
                                    restored,
                                    IdentityStack.EDGE,
                                    "POST",
                                    "/sessions/current",
                                    body("handle", session, "host", brand.host()))
                            .code())
                    .isEqualTo("CLOSED_MODE");
            assertThat(IdentityStack.call(restored, IdentityStack.EDGE, "GET", "/status", null)
                            .body()
                            .path("closed")
                            .asBoolean())
                    .isTrue();

            IdentityStack.asOwner("UPDATE security_epoch SET epoch = " + (epoch + 1));
            IdentityStack.pause(1_500);

            for (var answer : new IdentityStack.Response[] {
                IdentityStack.call(
                        restored,
                        IdentityStack.EDGE,
                        "POST",
                        "/sessions/current",
                        body("handle", session, "host", brand.host())),
                IdentityStack.call(
                        restored,
                        IdentityStack.EDGE,
                        "POST",
                        "/recoveries/completions",
                        body(
                                "host",
                                brand.host(),
                                "token",
                                token,
                                "password",
                                "an attempted new phrase",
                                "source",
                                source())),
                IdentityStack.call(
                        restored,
                        IdentityStack.EDGE,
                        "POST",
                        "/verifications",
                        body(
                                "host",
                                brand.host(),
                                "token",
                                verification,
                                "password",
                                "an attempted new phrase",
                                "acceptTerms",
                                true,
                                "source",
                                source()))
            }) {
                assertThat(answer.status()).as(answer.body().toString()).isIn(403, 409);
            }
            assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", UUID.fromString(subjectOf(email))))
                    .isEqualTo("RECOVERY_HOLD");
            assertThat(count("SELECT count(*) FROM session WHERE ended_at IS NULL"))
                    .isZero();
        }
        assertThatThrownBy(() -> IdentityStack.start(0)).hasStackTraceContaining("security-epoch-floor");
    }
}
