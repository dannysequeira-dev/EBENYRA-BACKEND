package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.Factor.together;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Passkeys of staff with a synthetic authenticator (A-AUT-10, 11, 20). */
class PasskeyIT {

    private final IdentityStack stack = IdentityStack.shared();

    private String challenge(String path, String handle) {
        var answer = stack.post(path, body("handle", handle));
        assertThat(answer.status()).as(answer.body().toString()).isEqualTo(200);
        return answer.text("challenge");
    }

    private IdentityStack.Response register(String handle, Authenticator authenticator) {
        String challenge = challenge("/factors/passkeys/options", handle);
        return stack.post(
                "/factors/passkeys",
                body("handle", handle, "challenge", challenge, "credential", authenticator.create(challenge)));
    }

    private IdentityStack.Response signIn(Authenticator authenticator, String challenge) {
        return stack.post(
                "/sessions/passkey", body("challenge", challenge, "credential", authenticator.get(challenge)));
    }

    private static String subjectOfHandle(String handle) {
        return IdentityStack.value("SELECT subject_id FROM session WHERE handle_digest = ?", TenancyStack.sha(handle));
    }

    @Test
    void aPasskeyIsRegisteredOnceAndOpensASessionAtTheHighestLevel() throws Exception {
        String session = StaffFixture.session(Duration.ZERO);
        UUID subject = UUID.fromString(subjectOfHandle(session));
        Authenticator authenticator = new Authenticator();

        var registered = register(session, authenticator);
        assertThat(registered.status()).as(registered.body().toString()).isEqualTo(200);
        assertThat(registered.body().path("recoveryCodes")).hasSize(10);
        String handle = registered.text("handle");

        authenticator.counter = 2;
        String challenge = challenge("/sessions/passkey/options", null);
        var answers = together(3, i -> signIn(authenticator, challenge));
        assertThat(answers)
                .filteredOn(r -> r.status() == 200)
                .hasSize(1)
                .allSatisfy(r -> assertThat(
                                r.body().path("session").path("assurance").asString(""))
                        .isEqualTo("L3"));

        // The counter has to go on.
        assertThat(signIn(authenticator, challenge("/sessions/passkey/options", null))
                        .status())
                .isEqualTo(403);
        authenticator.counter = 3;
        String again = challenge("/sessions/passkey/options", null);
        var stepped = stack.post(
                "/sessions/step-up/passkey",
                body("handle", handle, "challenge", again, "credential", authenticator.get(again)));
        assertThat(stepped.status()).as(stepped.body().toString()).isEqualTo(200);
        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND event_type = 'CredentialChanged'",
                        subject))
                .isOne();
        assertThat(IdentityStack.mail(
                                IdentityStack.value("SELECT email FROM login_name WHERE subject_id = ?", subject),
                                "METHOD_CHANGED",
                                0)
                        .token())
                .isEmpty();

        // The last second factor stays.
        String passkey = IdentityStack.value("SELECT id FROM passkey WHERE subject_id = ?", subject);
        assertThat(stack.post("/factors/passkeys/removal", body("handle", stepped.text("handle"), "passkeyId", passkey))
                        .code())
                .isEqualTo("LAST_METHOD");
    }

    @Test
    void whatIsNotExactlyRightIsRefused() {
        String session = StaffFixture.session(Duration.ZERO);
        for (String wrong : new String[] {"origin", "relying party", "user verification"}) {
            Authenticator authenticator = new Authenticator();
            if (wrong.equals("origin")) {
                authenticator.origin = "https://elsewhere.synthetic.test";
            } else if (wrong.equals("relying party")) {
                authenticator.relyingParty = "elsewhere.synthetic.test";
            } else {
                authenticator.userVerified = false;
            }
            assertThat(register(session, authenticator).code()).as(wrong).isEqualTo("CODE_REFUSED");
        }
        // A challenge of another ceremony, or one that was never given.
        Authenticator authenticator = new Authenticator();
        String other = challenge("/sessions/passkey/options", null);
        assertThat(stack.post(
                                "/factors/passkeys",
                                body("handle", session, "challenge", other, "credential", authenticator.create(other)))
                        .code())
                .isEqualTo("CODE_REFUSED");
        assertThat(signIn(authenticator, challenge("/sessions/passkey/options", null))
                        .status())
                .isEqualTo(403);
        assertThat(count(
                        "SELECT count(*) FROM passkey WHERE subject_id = ?", UUID.fromString(subjectOfHandle(session))))
                .isZero();
    }

    @Test
    void aPlayerHasNoPasskey() {
        var brand = IdentityStack.brand();
        String session = stack.session(brand, stack.player(brand));
        assertThat(stack.post("/factors/passkeys/options", body("handle", session, "host", brand.host()))
                        .status())
                .isNotEqualTo(200);
    }
}
