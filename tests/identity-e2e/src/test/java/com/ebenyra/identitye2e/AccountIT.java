package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static com.ebenyra.identitye2e.IdentityStack.value;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

/** Registration, verification, sign-in, password change and recovery (A-AUT-01, 06, 10, 16, 18, 20). */
class AccountIT {

    private final IdentityStack stack = IdentityStack.shared();

    @Test
    void theServiceFilterIsTheOnlyEntryAndOnlyTheEdgeMayCall() {
        assertThat(stack.service.getBeanNamesForType(SecurityFilterChain.class)).isEmpty();
        Object anything = body("handle", "x");
        assertThat(IdentityStack.call(stack.service, null, "POST", "/sessions/current", anything)
                        .status())
                .isEqualTo(401);
        assertThat(IdentityStack.call(stack.service, IdentityStack.OTHER, "POST", "/sessions/current", anything)
                        .status())
                .isEqualTo(403);
        assertThat(stack.post("/sessions/current", body("handle", "x".repeat(20_000)))
                        .status())
                .isEqualTo(413);
    }

    @Test
    void aPlayerRegistersWhereThePolicyAllowsItAndSignsIn() {
        var brand = IdentityStack.brand();
        String email = email();
        var accepted = stack.register(brand, email);
        assertThat(accepted.status()).isEqualTo(202);
        assertThat(stack.signIn(brand, email, PASSWORD).code()).isEqualTo("SIGN_IN_REFUSED");

        String token = mail(email, "VERIFY", 0).token();
        assertThat(stack.verify(brand, token, PASSWORD).status()).isEqualTo(200);
        assertThat(stack.verify(brand, token, PASSWORD).code()).isEqualTo("TOKEN_INVALID");
        var signedIn = stack.signIn(brand, email, PASSWORD);
        assertThat(signedIn.status()).isEqualTo(200);
        assertThat(signedIn.body().path("session").path("assurance").asString(""))
                .isEqualTo("L1");

        // Registering again says nothing to the caller and tells the owner.
        assertThat(stack.register(brand, email).body()).isEqualTo(accepted.body());
        assertThat(mail(email, "ALREADY_REGISTERED", 0).token()).isEmpty();

        UUID subject = UUID.fromString(subjectOf(email));
        assertThat(value("SELECT hash FROM password_credential WHERE subject_id = ?", subject))
                .startsWith("$argon2id$v=19$m=47104,t=2,p=1$");
        assertThat(value("SELECT terms_version FROM password_credential WHERE subject_id = ?", subject))
                .isEqualTo("sandbox-1");
        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND event_type = 'IdentityCreated'", subject))
                .isOne();
        // Nothing secret or personal in facts and audit.
        assertThat(count(
                        "SELECT count(*) FROM fact f, auth_audit a WHERE f.payload LIKE ? OR a::text LIKE ? "
                                + "OR a::text LIKE ?",
                        "%" + email + "%",
                        "%" + email + "%",
                        "%" + token + "%"))
                .isZero();

        var closed = IdentityStack.brand(Map.of("policy.value.access.player-registration", "false"));
        assertThat(stack.register(closed, email()).code()).isEqualTo("NOT_ALLOWED");
        var unresolved = IdentityStack.brand(Map.of("policy.value.auth.sign-in-methods", ""));
        assertThat(stack.register(unresolved, email()).code()).isEqualTo("NOT_ALLOWED");
        var unknownMethod = IdentityStack.brand(Map.of("policy.value.auth.sign-in-methods", "local,sms"));
        assertThat(stack.signIn(unknownMethod, email(), PASSWORD).code()).isEqualTo("NOT_ALLOWED");
        var needsFactor = IdentityStack.brand(Map.of("policy.value.auth.minimum-assurance", "AAL3"));
        assertThat(stack.signIn(needsFactor, email(), PASSWORD).code()).isEqualTo("NOT_ALLOWED");
        assertThat(stack.post("/registrations", body("host", "nobody.synthetic.test", "email", email()))
                        .code())
                .isEqualTo("NOT_ALLOWED");
        assertThat(stack.post("/registrations", body("email", email())).code()).isEqualTo("NOT_ALLOWED");
    }

    @Test
    void aRealmBelongsToOneTenant() {
        var mine = IdentityStack.brand();
        stack.player(mine);
        var theirs = IdentityStack.brand(UUID.randomUUID(), mine.realm(), Map.of());
        assertThat(stack.register(theirs, email()).code()).isEqualTo("NOT_ALLOWED");
        var second = IdentityStack.brand(mine.tenant(), UUID.randomUUID(), Map.of());
        assertThat(stack.register(second, email()).code()).isEqualTo("NOT_ALLOWED");
    }

    @Test
    void anOlderHashIsUpgradedAtSignIn() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        UUID subject = UUID.fromString(subjectOf(email));
        String old = new Argon2PasswordEncoder(16, 32, 1, 19_456, 2).encode(PASSWORD);
        IdentityStack.asOwner(
                "UPDATE password_credential SET hash = '" + old + "' WHERE subject_id = '" + subject + "'");

        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(200);

        assertThat(value("SELECT hash FROM password_credential WHERE subject_id = ?", subject))
                .startsWith("$argon2id$v=19$m=47104,t=2,p=1$");
    }

    @Test
    void passwordsAreJudgedByLengthAndBlocklistAndNotByComposition() {
        var brand = IdentityStack.brand();
        String email = email();
        stack.register(brand, email);
        String token = mail(email, "VERIFY", 0).token();

        assertThat(stack.verify(brand, token, "fourteen chars").code()).isEqualTo("PASSWORD_LENGTH");
        assertThat(stack.verify(brand, token, "p".repeat(129)).code()).isEqualTo("PASSWORD_LENGTH");
        for (String common : new String[] {
            "passwordpassword", "PASSWORDPASSWORD", "abababababababab", "abcdefghijklmnopqr", email, "ebenyraebenyra1"
        }) {
            assertThat(stack.verify(brand, token, common).code()).as(common).isEqualTo("PASSWORD_TOO_COMMON");
        }
        // A refused password consumes nothing; only letters and spaces are fine.
        assertThat(stack.verify(brand, token, "quiet harbor violet").status()).isEqualTo(200);
    }

    @Test
    void nothingThatAStrangerSetBeforeVerificationWorks() {
        var brand = IdentityStack.brand();
        String email = email();
        stack.register(brand, email);
        // The stranger never reads the mailbox, so there is nothing that the stranger can have set.
        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(403);
        stack.register(brand, email);
        String first = mail(email, "VERIFY", 0).token();
        String second = mail(email, "VERIFY", 1).token();
        assertThat(count("SELECT count(*) FROM login_name WHERE email = ?", email))
                .isOne();

        assertThat(stack.verify(brand, second, "the person chooses this one").status())
                .isEqualTo(200);
        assertThat(stack.verify(brand, first, "the stranger would choose this").code())
                .isEqualTo("TOKEN_INVALID");
        assertThat(count(
                        "SELECT count(*) FROM password_credential WHERE subject_id = ?",
                        UUID.fromString(subjectOf(email))))
                .isOne();
    }

    @Test
    void signInReplacesTheHandleThatTheBrowserHeld() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String before = stack.session(brand, email);
        String after =
                stack.signIn(brand, email, PASSWORD, source(), null, before).text("handle");

        assertThat(after).isNotEmpty().isNotEqualTo(before);
        assertThat(stack.current(brand, before, false).code()).isEqualTo("SESSION_INVALID");
        assertThat(stack.current(brand, after, false).status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM session WHERE handle_digest IN (?, ?)", before, after))
                .isZero();
    }

    @Test
    void aChangedPasswordEndsTheOtherSessionsAndIsAnnounced() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String other = stack.session(brand, email);
        String mine = stack.session(brand, email);
        String next = "another long pass phrase 2";

        var wrong = stack.post(
                "/password",
                body(
                        "handle",
                        mine,
                        "host",
                        brand.host(),
                        "currentPassword",
                        "not it at all, no",
                        "newPassword",
                        next));
        assertThat(wrong.code()).isEqualTo("SIGN_IN_REFUSED");
        var changed = stack.post(
                "/password",
                body("handle", mine, "host", brand.host(), "currentPassword", PASSWORD, "newPassword", next));
        assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);

        assertThat(stack.current(brand, other, false).status()).isEqualTo(403);
        assertThat(stack.current(brand, mine, false).status()).isEqualTo(403);
        assertThat(stack.current(brand, changed.text("handle"), false).status()).isEqualTo(200);
        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(403);
        assertThat(stack.signIn(brand, email, next).status()).isEqualTo(200);
        assertThat(mail(email, "PASSWORD_CHANGED", 0).token()).isEmpty();
        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND event_type = 'CredentialChanged'",
                        UUID.fromString(subjectOf(email))))
                .isOne();
    }

    @Test
    void recoveryWorksOnceEndsSessionsAndIsVoidAfterAnotherChange() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        Object request = body("host", brand.host(), "email", email, "source", source());
        assertThat(stack.post("/recoveries", request).status()).isEqualTo(202);
        String first = mail(email, "RECOVER", 0).token();
        stack.post("/recoveries", request);
        String second = mail(email, "RECOVER", 1).token();

        String next = "recovered long pass phrase";
        Object completion = body("host", brand.host(), "token", first, "password", next);
        assertThat(stack.post("/recoveries/completions", completion).status()).isEqualTo(200);
        assertThat(stack.post("/recoveries/completions", completion).code()).isEqualTo("TOKEN_INVALID");
        assertThat(stack.post("/recoveries/completions", body("host", brand.host(), "token", second, "password", next))
                        .code())
                .isEqualTo("TOKEN_INVALID");
        assertThat(stack.current(brand, session, false).status()).isEqualTo(403);
        assertThat(stack.signIn(brand, email, next).status()).isEqualTo(200);
        mail(email, "PASSWORD_CHANGED", 0);

        // An expired token is void too. The mail window of the name has to pass first.
        IdentityStack.CLOCK.advance(java.time.Duration.ofMinutes(16));
        stack.post("/recoveries", request);
        String third = mail(email, "RECOVER", 2).token();
        IdentityStack.CLOCK.advance(java.time.Duration.ofMinutes(16));
        IdentityStack.awaitDirectory();
        assertThat(stack.post("/recoveries/completions", body("host", brand.host(), "token", third, "password", next))
                        .code())
                .isEqualTo("TOKEN_INVALID");
    }
}
