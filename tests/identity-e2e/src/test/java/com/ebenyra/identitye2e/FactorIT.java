package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.Factor.together;
import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.SecretSealer;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Second factor, recovery codes, step-up and the limits of guesses (A-AUT-07, 10, 15, 17, 20). */
class FactorIT {

    private final IdentityStack stack = IdentityStack.shared();

    private static UUID id(String email) {
        return UUID.fromString(subjectOf(email));
    }

    @Test
    void anEnrolledSubjectNeedsTheFactorAndAStepIsUsedOnce() throws Exception {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String other = stack.session(brand, email);
        Factor factor = Factor.enrol(stack, brand, email, stack.session(brand, email));

        // The enrolment ended every other session, replaced the handle and sent a notice.
        assertThat(stack.current(brand, other, false).status()).isEqualTo(403);
        assertThat(stack.current(brand, factor.handle(), false).text("assurance"))
                .isEqualTo("L2");
        assertThat(mail(email, "METHOD_CHANGED", 0).token()).isEmpty();
        assertThat(factor.recovery()).hasSize(10).doesNotHaveDuplicates();
        assertThat(count("SELECT count(*) FROM totp_factor WHERE position(? in secret) > 0", (Object) factor.secret()))
                .isZero();

        String code = factor.next();
        String first = factor.challenge(stack);
        String second = factor.challenge(stack);
        var answers = together(2, i -> factor.complete(stack, i == 0 ? first : second, code, null));
        assertThat(answers).extracting(IdentityStack.Response::status).containsExactlyInAnyOrder(200, 403);
        assertThat(answers)
                .filteredOn(r -> r.status() == 200)
                .first()
                .satisfies(r -> assertThat(
                                r.body().path("session").path("assurance").asString(""))
                        .isEqualTo("L2"));

        // A challenge opens one session, also when two codes arrive with it.
        String challenge = factor.challenge(stack);
        String next = factor.next();
        var twice = together(2, i -> factor.complete(stack, challenge, next, null));
        assertThat(twice).filteredOn(r -> r.status() == 200).hasSize(1);
    }

    @Test
    void aRecoveryCodeWorksOnceAndOnlyEnrolsAgain() throws Exception {
        var brand = IdentityStack.brand();
        Factor factor = Factor.enrol(stack, brand);
        String recovery = factor.recovery().get(0);
        String first = factor.challenge(stack);
        String second = factor.challenge(stack);

        var answers = together(
                2,
                i -> stack.post(
                        "/sessions/factor",
                        body("host", brand.host(), "challenge", i == 0 ? first : second, "recoveryCode", recovery)));

        assertThat(answers).extracting(IdentityStack.Response::status).containsExactlyInAnyOrder(200, 403);
        var restricted =
                answers.stream().filter(r -> r.status() == 200).findFirst().orElseThrow();
        assertThat(restricted.text("status")).isEqualTo("ENROLMENT_REQUIRED");
        String handle = restricted.text("handle");
        assertThat(stack.current(brand, handle, false).status()).isEqualTo(403);
        assertThat(stack.post("/sessions/list", body("handle", handle, "host", brand.host()))
                        .status())
                .isEqualTo(403);
        assertThat(stack.post("/methods/password/removal", body("handle", handle, "host", brand.host()))
                        .status())
                .isEqualTo(403);
        Factor replaced = Factor.enrol(stack, brand, factor.email(), handle);
        assertThat(stack.current(brand, replaced.handle(), false).status()).isEqualTo(200);
        assertThat(stack.current(brand, factor.handle(), false).status()).isEqualTo(403);
        // The codes of the replaced factor are gone.
        assertThat(stack.post(
                                "/sessions/factor",
                                body(
                                        "host", brand.host(),
                                        "challenge", replaced.challenge(stack),
                                        "recoveryCode", factor.recovery().get(1)))
                        .code())
                .isEqualTo("CODE_REFUSED");
    }

    @Test
    void sensitiveChangesNeedARecentAuthenticationWithTheFactor() {
        var brand = IdentityStack.brand();
        Factor factor = Factor.enrol(stack, brand);
        IdentityStack.CLOCK.advance(Duration.ofMinutes(11));
        IdentityStack.awaitDirectory();
        String handle = factor.handle();
        String next = "another long pass phrase 2";
        Object change = body("handle", handle, "host", brand.host(), "currentPassword", PASSWORD, "newPassword", next);

        assertThat(stack.post("/password", change).code()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(stack.post("/methods/password/removal", body("handle", handle, "host", brand.host()))
                        .code())
                .isEqualTo("STEP_UP_REQUIRED");
        // A password alone does not authenticate again.
        assertThat(stack.post("/sessions/step-up", body("handle", handle, "host", brand.host(), "password", PASSWORD))
                        .code())
                .isEqualTo("CODE_REFUSED");
        var again = stack.post(
                "/sessions/step-up",
                body("handle", handle, "host", brand.host(), "password", PASSWORD, "code", factor.next()));
        assertThat(again.status()).as(again.body().toString()).isEqualTo(200);
        assertThat(stack.current(brand, handle, false).status()).isEqualTo(403);
        var changed = stack.post(
                "/password",
                body(
                        "handle",
                        again.text("handle"),
                        "host",
                        brand.host(),
                        "currentPassword",
                        PASSWORD,
                        "newPassword",
                        next));
        assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);
        assertThat(mail(factor.email(), "PASSWORD_CHANGED", 0).token()).isEmpty();

        // Removing the factor needs the factor.
        String current = changed.text("handle");
        assertThat(stack.post(
                                "/factors/totp/removal",
                                body("handle", current, "host", brand.host(), "code", factor.wrong()))
                        .code())
                .isEqualTo("CODE_REFUSED");
        assertThat(stack.post(
                                "/factors/totp/removal",
                                body("handle", current, "host", brand.host(), "code", factor.next()))
                        .status())
                .isEqualTo(200);
        assertThat(stack.signIn(brand, factor.email(), next).text("status")).isEqualTo("SIGNED_IN");
    }

    @Test
    void guessedCodesMeetALimitOfTheSubjectThatRecoveryByMailDoesNotClear() throws Exception {
        var brand = IdentityStack.brand();
        Factor factor = Factor.enrol(stack, brand);
        String home = source();
        var known = factor.complete(stack, factor.challenge(stack), factor.next(), null);
        String device = known.text("deviceToken");
        String wrong = factor.wrong();
        String challenge = factor.challenge(stack);

        // Parallel guesses count one after another, from as many sources.
        var guesses = together(14, i -> factor.complete(stack, challenge, wrong, null));

        assertThat(guesses).filteredOn(r -> r.code().equals("CODE_REFUSED")).hasSize(10);
        assertThat(guesses).filteredOn(r -> r.code().equals("TRY_LATER")).hasSize(4);
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND reason_code = 'FACTOR_WRONG'",
                        factor.email().isEmpty() ? "" : subjectOf(factor.email())))
                .isEqualTo(10);
        // The limited answers are counted, not written one by one to the audit, which nobody can delete.
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND reason_code = 'FACTOR_LIMITED'",
                        subjectOf(factor.email())))
                .isZero();
        assertThat(mail(factor.email(), "SECOND_FACTOR_LIMIT", 0).token()).isEmpty();
        assertThat(factor.complete(stack, factor.challenge(stack), factor.next(), null)
                        .code())
                .isEqualTo("TRY_LATER");
        // The owner signs in from the known browser and goes on in a live session.
        var owner = factor.complete(stack, factor.challenge(stack), factor.next(), device);
        assertThat(owner.status()).as(owner.body().toString()).isEqualTo(200);

        Object request = body("host", brand.host(), "email", factor.email(), "source", home);
        stack.post("/recoveries", request);
        stack.post(
                "/recoveries/completions",
                body(
                        "host", brand.host(),
                        "token", mail(factor.email(), "RECOVER", 0).token(),
                        "password", PASSWORD));
        assertThat(factor.complete(stack, factor.challenge(stack), factor.next(), null)
                        .code())
                .isEqualTo("TRY_LATER");
        assertThat(count("SELECT count(*) FROM attempt WHERE kind = 'FACTOR' AND outcome = 'FAILED' AND at > now() - "
                        + "interval '1 day'"))
                .isGreaterThanOrEqualTo(10);
    }

    @Test
    void aPasswordChangedWithTheFactorClearsTheCounterAndRightCodesAreNeverCounted() {
        var brand = IdentityStack.brand();
        Factor factor = Factor.enrol(stack, brand);
        String challenge = factor.challenge(stack);
        for (int i = 0; i < 9; i++) {
            assertThat(factor.complete(stack, challenge, factor.wrong(), null).code())
                    .isEqualTo("CODE_REFUSED");
        }
        // The session of the owner has a counter of its own.
        var again = stack.post(
                "/sessions/step-up",
                body("handle", factor.handle(), "host", brand.host(), "password", PASSWORD, "code", factor.next()));
        assertThat(again.status()).as(again.body().toString()).isEqualTo(200);
        String next = "another long pass phrase 3";
        assertThat(stack.post(
                                "/password",
                                body(
                                        "handle",
                                        again.text("handle"),
                                        "host",
                                        brand.host(),
                                        "currentPassword",
                                        PASSWORD,
                                        "newPassword",
                                        next))
                        .status())
                .isEqualTo(200);
        for (int i = 0; i < 12; i++) {
            var first = stack.signIn(brand, factor.email(), next);
            assertThat(factor.complete(stack, first.text("challenge"), factor.next(), null)
                            .status())
                    .as("sign-in %s", i)
                    .isEqualTo(200);
        }
    }

    @Test
    void aBookThatRequiresAFactorOpensOnlyTheEnrolmentToSomeoneWithoutOne() {
        var brand = IdentityStack.brand(Map.of("policy.value.auth.minimum-assurance", "AAL2"));
        String email = stack.player(brand);

        var first = stack.signIn(brand, email, PASSWORD);
        assertThat(first.text("status")).isEqualTo("ENROLMENT_REQUIRED");
        assertThat(first.text("deviceToken")).isEmpty();
        assertThat(stack.current(brand, first.text("handle"), false).status()).isEqualTo(403);
        Factor factor = Factor.enrol(stack, brand, email, first.text("handle"));
        assertThat(stack.current(brand, factor.handle(), false).status()).isEqualTo(200);
        assertThat(stack.post(
                                "/factors/totp/removal",
                                body("handle", factor.handle(), "host", brand.host(), "code", factor.next()))
                        .code())
                .isEqualTo("NOT_ALLOWED");
    }

    @Test
    void staffWithAFactorSignInAndCannotRemoveIt() {
        String email = StaffFixture.subject();
        byte[] secret = "synthetic-staff-secr".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var factors = stack.service.getBean(Factors.class);
        var sealed = stack.service.getBean(SecretSealer.class).seal(secret, id(email));
        stack.service
                .getBean(com.ebenyra.common.application.ports.UnitOfWork.class)
                .run(() -> {
                    factors.savePending(id(email), sealed);
                    factors.confirm(id(email), 0, IdentityStack.CLOCK.instant());
                });

        var first = stack.signIn(null, email, PASSWORD);
        assertThat(first.text("status")).isEqualTo("FACTOR_REQUIRED");
        IdentityStack.CLOCK.advance(Duration.ofSeconds(60));
        var signedIn =
                stack.post("/sessions/factor", body("challenge", first.text("challenge"), "code", Factor.code(secret)));
        assertThat(signedIn.status()).as(signedIn.body().toString()).isEqualTo(200);
        assertThat(stack.post(
                                "/factors/totp/removal",
                                body("handle", signedIn.text("handle"), "code", Factor.code(secret)))
                        .code())
                .isEqualTo("NOT_ALLOWED");
        // A challenge of the staff host is none at a brand.
        var brand = IdentityStack.brand();
        var other = stack.signIn(null, email, PASSWORD);
        assertThat(stack.post(
                                "/sessions/factor",
                                body("host", brand.host(), "challenge", other.text("challenge"), "code", "000000"))
                        .code())
                .isEqualTo("TOKEN_INVALID");
    }

    @Test
    void lockAndDisableNeedTheirOwnPermissionAndCannotBeUndoneHere() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        Object lock = body("subjectId", id(email).toString(), "action", "LOCK");

        // Past the hour of any containments of other tests.
        IdentityStack.CLOCK.advance(Duration.ofHours(2));
        IdentityStack.awaitDirectory();
        assertThat(stack.post("/subjects/containment", lock).status()).isEqualTo(403);
        assertThat(IdentityStack.call(stack.service, IdentityStack.SECURITY, "POST", "/subjects/containment", lock)
                        .status())
                .isEqualTo(200);
        assertThat(stack.current(brand, session, false).status()).isEqualTo(403);
        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(403);
        assertThat(mail(email, "ACCOUNT_RESTRICTED", 0).token()).isEmpty();
        assertThat(IdentityStack.call(stack.service, IdentityStack.SECURITY, "POST", "/subjects/containment", lock)
                        .code())
                .isEqualTo("STATE_CONFLICT");
        assertThat(IdentityStack.call(
                                stack.service,
                                IdentityStack.SECURITY,
                                "POST",
                                "/subjects/containment",
                                body("subjectId", id(email).toString(), "action", "DISABLE"))
                        .status())
                .isEqualTo(200);
        assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", id(email)))
                .isEqualTo("DISABLED");
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND operation = 'subject.contain' "
                                + "AND actor_kind = 'WORKLOAD' AND tenant_id = ?",
                        id(email).toString(),
                        brand.tenant()))
                .isEqualTo(2);
    }
}
