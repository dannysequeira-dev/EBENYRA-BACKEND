package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.Factor.together;
import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.Housekeeping;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** The findings of the security review of slice A, and the purge. */
class ReviewIT {

    private final IdentityStack stack = IdentityStack.shared();

    private static IdentityStack.Response post(ConfigurableApplicationContext context, String path, Object body) {
        return IdentityStack.call(context, IdentityStack.EDGE, "POST", path, body);
    }

    @Test
    void aMissingOrMalformedSourceIsRefusedAndAnIpv6NetworkIsOneSource() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        for (String bad : new String[] {null, "", "host.synthetic.test", "10.0.0", "10.0.0.1:80", "010.0.0.1", "::g"}) {
            var body = body("host", brand.host(), "email", email, "password", PASSWORD, "source", bad);
            assertThat(IdentityStack.call(stack.service, IdentityStack.EDGE, "POST", "/sessions", body)
                            .code())
                    .as(String.valueOf(bad))
                    .isEqualTo("SOURCE_REQUIRED");
        }
        // Five failures of one address, then others of the same /64 are delayed like it.
        for (int i = 0; i < 5; i++) {
            stack.signIn(brand, email, "wrong guess " + i, "2001:db8:1:2::" + (i + 1), null, null);
        }
        assertThat(stack.signIn(brand, email, PASSWORD, "2001:DB8:1:2:ffff::9", null, null)
                        .code())
                .isEqualTo("TRY_LATER");
        assertThat(stack.signIn(brand, email, PASSWORD, "2001:db8:1:3::1", null, null)
                        .status())
                .isEqualTo(200);
        for (int i = 0; i < 5; i++) {
            stack.signIn(brand, email, "wrong again " + i, "::ffff:192.0.2.77", null, null);
        }
        assertThat(stack.signIn(brand, email, PASSWORD, "192.0.2.77", null, null)
                        .code())
                .isEqualTo("TRY_LATER");
    }

    @Test
    void oneSourceAndOneRealmAreLimitedOverAllNames() throws Exception {
        var brand = IdentityStack.brand();
        String owner = stack.player(brand);
        String device = stack.signIn(brand, owner, PASSWORD).text("deviceToken");
        var other = IdentityStack.brand();
        String elsewhere = stack.player(other);
        try (var limited = IdentityStack.start(
                1,
                "--ebenyra.identity.limits.source-failures=6",
                "--ebenyra.identity.limits.realm-failures=10",
                "--ebenyra.identity.limits.realm-requests=4")) {
            IdentityStack.pause(1_000);
            String source = source();
            var parallel = together(
                    12,
                    i -> post(
                            limited,
                            "/sessions",
                            body(
                                    "host",
                                    brand.host(),
                                    "email",
                                    email(),
                                    "password",
                                    "a wrong pass phrase",
                                    "source",
                                    source)));
            // Parallel reservations of one source count one after another. A busy hasher voids its own.
            assertThat(parallel)
                    .filteredOn(r -> r.code().equals("SIGN_IN_REFUSED"))
                    .hasSizeLessThanOrEqualTo(6);
            assertThat(parallel).filteredOn(r -> r.code().equals("TRY_LATER")).hasSizeGreaterThanOrEqualTo(6);
            for (int i = 0; i < 12; i++) {
                post(
                        limited,
                        "/sessions",
                        body("host", brand.host(), "email", email(), "password", "a wrong phrase", "source", source()));
            }
            // A realm over its limit refuses those who have failed, and hears everyone else.
            assertThat(post(
                                    limited,
                                    "/sessions",
                                    body(
                                            "host",
                                            brand.host(),
                                            "email",
                                            owner,
                                            "password",
                                            PASSWORD,
                                            "source",
                                            source()))
                            .status())
                    .isEqualTo(200);
            String guessing = source();
            for (int i = 0; i < 3; i++) {
                post(
                        limited,
                        "/sessions",
                        body("host", brand.host(), "email", email(), "password", "a wrong phrase", "source", guessing));
            }
            assertThat(post(
                                    limited,
                                    "/sessions",
                                    body(
                                            "host",
                                            brand.host(),
                                            "email",
                                            owner,
                                            "password",
                                            PASSWORD,
                                            "source",
                                            guessing))
                            .code())
                    .isEqualTo("TRY_LATER");
            // Neither does it end the work of a live session.
            String live = post(
                            limited,
                            "/sessions",
                            body("host", brand.host(), "email", owner, "password", PASSWORD, "source", source()))
                    .text("handle");
            assertThat(post(
                                    limited,
                                    "/sessions/step-up",
                                    body(
                                            "handle",
                                            live,
                                            "host",
                                            brand.host(),
                                            "password",
                                            PASSWORD,
                                            "source",
                                            guessing))
                            .status())
                    .isEqualTo(200);
            // A known browser, and another realm, are not held by it.
            assertThat(post(
                                    limited,
                                    "/sessions",
                                    body(
                                            "host", brand.host(),
                                            "email", owner,
                                            "password", PASSWORD,
                                            "deviceToken", device,
                                            "source", source()))
                            .status())
                    .isEqualTo(200);
            assertThat(post(
                                    limited,
                                    "/sessions",
                                    body(
                                            "host",
                                            other.host(),
                                            "email",
                                            elsewhere,
                                            "password",
                                            PASSWORD,
                                            "source",
                                            source()))
                            .status())
                    .isEqualTo(200);

            var fresh = IdentityStack.brand();
            String eager = source();
            for (int i = 0; i < 4; i++) {
                assertThat(post(
                                        limited,
                                        "/registrations",
                                        body("host", fresh.host(), "email", email(), "source", eager))
                                .status())
                        .isEqualTo(202);
            }
            assertThat(post(limited, "/registrations", body("host", fresh.host(), "email", email(), "source", eager))
                            .code())
                    .isEqualTo("TRY_LATER");
            assertThat(post(limited, "/registrations", body("host", fresh.host(), "email", email(), "source", source()))
                            .status())
                    .isEqualTo(202);
        }
    }

    @Test
    void manyAddressesOfOneLargerNetworkAreLimitedTogether() {
        var brand = IdentityStack.brand();
        String owner = stack.player(brand);
        try (var limited = IdentityStack.start(1, "--ebenyra.identity.limits.aggregate-failures=8")) {
            IdentityStack.pause(1_000);
            for (String[] network : new String[][] {{"203.0.113.", ""}, {"2001:db8:7:", "::1"}}) {
                for (int i = 1; i <= 8; i++) {
                    assertThat(post(
                                            limited,
                                            "/sessions",
                                            body(
                                                    "host",
                                                    brand.host(),
                                                    "email",
                                                    email(),
                                                    "password",
                                                    "a wrong phrase",
                                                    "source",
                                                    network[0] + i + network[1]))
                                    .code())
                            .isEqualTo("SIGN_IN_REFUSED");
                }
                assertThat(post(
                                        limited,
                                        "/sessions",
                                        body(
                                                "host",
                                                brand.host(),
                                                "email",
                                                owner,
                                                "password",
                                                PASSWORD,
                                                "source",
                                                network[0] + 9 + network[1]))
                                .code())
                        .isEqualTo("TRY_LATER");
            }
        }
    }

    @Test
    void aLiveSessionHasAPasswordCounterOfItsOwn() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String first = stack.session(brand, email);
        String second = stack.session(brand, email);
        for (int i = 0; i < 5; i++) {
            assertThat(stack.post(
                                    "/sessions/step-up",
                                    body("handle", first, "host", brand.host(), "password", "a wrong pass phrase"))
                            .status())
                    .isEqualTo(403);
        }
        assertThat(stack.post("/sessions/step-up", body("handle", first, "host", brand.host(), "password", PASSWORD))
                        .code())
                .isEqualTo("TRY_LATER");
        assertThat(stack.post("/sessions/step-up", body("handle", second, "host", brand.host(), "password", PASSWORD))
                        .status())
                .isEqualTo(200);
        assertThat(stack.signIn(brand, email, PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void thePasswordChangeNeedsAVerifiedLocalNameOfTheSameSubject() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        IdentityStack.asOwner("UPDATE login_name SET kind = 'HINT', verified_at = NULL WHERE subject_id = '"
                + subjectOf(email) + "'");

        assertThat(stack.post(
                                "/password",
                                body(
                                        "handle",
                                        session,
                                        "host",
                                        brand.host(),
                                        "currentPassword",
                                        PASSWORD,
                                        "newPassword",
                                        "another long pass phrase 4"))
                        .status())
                .isEqualTo(403);
    }

    @Test
    void aMailServiceThatHangsDoesNotStopTheDirectory() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        UUID subject = UUID.fromString(subjectOf(email));
        var notices = stack.service.getBean(Notices.class);
        IdentityStack.mailHangs = true;
        try {
            stack.service.getBean(UnitOfWork.class).run(() -> {
                for (int i = 0; i < 4; i++) {
                    notices.queue(
                            subject, Mailer.Kind.PASSWORD_CHANGED, brand.host(), 1, IdentityStack.CLOCK.instant());
                }
            });
            IdentityStack.pause(1_000);
            // Published while a notice hangs: the refresh reads it in its usual time.
            var published = IdentityStack.brand();
            assertThat(stack.post("/registrations", body("host", published.host(), "email", email()))
                            .status())
                    .isEqualTo(202);
        } finally {
            IdentityStack.mailHangs = false;
            IdentityStack.asOwner("UPDATE notice SET sent_at = now() WHERE subject_id = '" + subject + "'");
        }
    }

    @Test
    void aMinimumResponseBelowTheMeasuredVerificationStopsTheStart() {
        assertThatThrownBy(() -> IdentityStack.start(1, "--ebenyra.identity.minimum-response=1ms"))
                .hasStackTraceContaining("minimum-response is below");
    }

    @Test
    void registrationAndRecoveryHaveBudgetsOfTheirOwn() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        for (int i = 0; i < 5; i++) {
            stack.register(brand, email);
        }
        mail(email, "ALREADY_REGISTERED", 1);
        stack.post("/recoveries", body("host", brand.host(), "email", email));
        assertThat(mail(email, "RECOVER", 0).token()).isNotEmpty();
    }

    @Test
    void factsAndAuditCarryTheTenantAndAnonymousActionsNameNobodyAsActor() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        stack.signIn(brand, email, "a wrong pass phrase");
        stack.post("/recoveries", body("host", brand.host(), "email", email));
        stack.post("/sessions/sign-out", body("handle", session, "host", brand.host()));
        UUID subject = UUID.fromString(subjectOf(email));

        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND tenant_id IS DISTINCT FROM ?",
                        subject,
                        brand.tenant()))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND tenant_id IS DISTINCT FROM ?",
                        subject.toString(),
                        brand.tenant()))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND actor_kind = 'ANONYMOUS' "
                                + "AND actor_id IS NULL AND (operation IN ('registration.request', 'recovery.request') "
                                + "OR reason_code = 'WRONG_PASSWORD')",
                        subject.toString()))
                .isEqualTo(3);
        assertThat(count(
                        "SELECT count(*) FROM auth_audit WHERE target = ? AND outcome = 'DONE' "
                                + "AND actor_kind = 'SUBJECT' AND actor_id = ?",
                        subject.toString(),
                        subject.toString()))
                .isPositive();
    }

    @Test
    void aNoticeSurvivesAMailServiceThatIsDownAndHoldsNoToken() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        UUID subject = UUID.fromString(subjectOf(email));
        IdentityStack.mailDown = true;
        try {
            assertThat(stack.post(
                                    "/password",
                                    body(
                                            "handle",
                                            session,
                                            "host",
                                            brand.host(),
                                            "currentPassword",
                                            PASSWORD,
                                            "newPassword",
                                            "another long pass phrase 4"))
                            .status())
                    .isEqualTo(200);
            IdentityStack.pause(600);
            assertThat(count(
                            "SELECT count(*) FROM notice WHERE subject_id = ? AND sent_at IS NULL "
                                    + "AND attempts > 0",
                            subject))
                    .isOne();
        } finally {
            IdentityStack.mailDown = false;
        }
        IdentityStack.CLOCK.advance(Duration.ofMinutes(2));
        assertThat(mail(email, "PASSWORD_CHANGED", 0).token()).isEmpty();
        IdentityStack.pause(300);
        assertThat(count("SELECT count(*) FROM notice WHERE subject_id = ? AND sent_at IS NOT NULL", subject))
                .isOne();
    }

    @Test
    void theNoticesOfOneTenantDoNotHoldThoseOfAnother() {
        var busy = IdentityStack.brand();
        var quiet = IdentityStack.brand();
        String first = stack.player(busy);
        String second = stack.player(quiet);
        var notices = stack.service.getBean(Notices.class);
        var transaction = stack.service.getBean(UnitOfWork.class);
        // Due in a day, so that the running dispatcher leaves them to this test.
        Instant later = IdentityStack.CLOCK.instant().plus(Duration.ofDays(1));
        transaction.run(() -> {
            for (int i = 0; i < 3; i++) {
                notices.queue(UUID.fromString(subjectOf(first)), Mailer.Kind.PASSWORD_CHANGED, busy.host(), 1, later);
            }
            notices.queue(UUID.fromString(subjectOf(second)), Mailer.Kind.METHOD_CHANGED, quiet.host(), 0, later);
        });

        var due = transaction.call(() -> notices.claim(later.plusSeconds(1), 2, 1000));

        assertThat(due).filteredOn(n -> n.recipient().equals(first)).hasSize(2);
        assertThat(due).filteredOn(n -> n.recipient().equals(second)).hasSize(1);
        IdentityStack.asOwner("UPDATE notice SET sent_at = now() WHERE subject_id IN ('" + subjectOf(first) + "', '"
                + subjectOf(second) + "')");
    }

    @Test
    void anOlderCheaperHashTakesNoLessTimeThanAnUnknownName() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        UUID subject = UUID.fromString(subjectOf(email));
        String old = new org.springframework.security.crypto.argon2.Argon2PasswordEncoder(16, 32, 1, 19_456, 2)
                .encode(PASSWORD);
        IdentityStack.asOwner(
                "UPDATE password_credential SET hash = '" + old + "' WHERE subject_id = '" + subject + "'");

        long known = millis(() -> stack.signIn(brand, email, "a wrong pass phrase"));
        long unknown = millis(() -> stack.signIn(brand, email(), "a wrong pass phrase"));

        // The stack states a minimum of 400 ms.
        assertThat(known).isGreaterThanOrEqualTo(400);
        assertThat(unknown).isGreaterThanOrEqualTo(400);
        assertThat(Math.abs(known - unknown)).isLessThan(100);
    }

    private static long millis(Runnable work) {
        long start = System.nanoTime();
        work.run();
        return (System.nanoTime() - start) / 1_000_000;
    }

    @Test
    void attemptKeysAreNotPlainDigests() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        stack.signIn(brand, email, "a wrong pass phrase", "198.51.100.9", null, null);

        for (String plain : new String[] {
            "source|v4:198.51.100.9", "name|" + brand.realm() + "|" + email, brand.realm() + "|" + email
        }) {
            assertThat(count(
                            "SELECT count(*) FROM attempt WHERE source_key = ? OR name_key = ?",
                            TenancyStack.sha(plain),
                            TenancyStack.sha(plain)))
                    .isZero();
        }
    }

    @Test
    void thePurgeRemovesWhatIsOverAndFreesAbandonedNames() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        stack.post("/sessions/sign-out", body("handle", session, "host", brand.host()));
        String abandoned = email();
        stack.register(brand, abandoned);
        mail(abandoned, "VERIFY", 0);
        UUID pending =
                UUID.fromString(IdentityStack.value("SELECT subject_id FROM login_name WHERE email = ?", abandoned));
        UUID subject = UUID.fromString(subjectOf(email));

        IdentityStack.CLOCK.advance(Duration.ofDays(91));
        stack.service.getBean(Housekeeping.class).purge();

        assertThat(count("SELECT count(*) FROM session WHERE subject_id = ?", subject))
                .isZero();
        assertThat(count("SELECT count(*) FROM device WHERE subject_id = ?", subject))
                .isZero();
        assertThat(count("SELECT count(*) FROM one_time_token WHERE subject_id IN (?, ?)", subject, pending))
                .isZero();
        assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", pending))
                .isEqualTo("EXPIRED");
        assertThat(count("SELECT count(*) FROM login_name WHERE subject_id = ?", pending))
                .isZero();
        assertThat(count("SELECT count(*) FROM auth_audit WHERE target = ?", subject.toString()))
                .isPositive();
        IdentityStack.awaitDirectory();
        assertThat(stack.register(brand, abandoned).status()).isEqualTo(202);
        assertThat(mail(abandoned, "VERIFY", 1).token()).isNotEmpty();
    }
}
