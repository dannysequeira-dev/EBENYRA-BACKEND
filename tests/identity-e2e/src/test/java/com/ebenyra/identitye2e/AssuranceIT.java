package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.PROVIDER;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.identity.DerivedId;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The findings of the second security review, the faults of the provider path and the limit of containments. */
class AssuranceIT {

    private static final Logger LOG = LoggerFactory.getLogger(AssuranceIT.class);

    private final IdentityStack stack = IdentityStack.shared();

    private static IdentityStack.Brand google() {
        return IdentityStack.brand(
                IdentityStack.GOOGLE_TENANT,
                IdentityStack.GOOGLE_REALM,
                Map.of("policy.value.auth.sign-in-methods", "local,google"));
    }

    private Map<String, Object> callback(
            IdentityStack.Brand brand,
            String handle,
            String account,
            String email,
            Consumer<StubProvider.Token> change) {
        var started = stack.post(
                "/federated/start",
                body("host", brand.host(), "purpose", handle == null ? "LOGIN" : "LINK", "handle", handle));
        assertThat(started.status()).as(started.body().toString()).isEqualTo(200);
        String url = started.text("authorizationUrl");
        assertThat(StubProvider.query(url).get("max_age")).isEqualTo("300");
        return body(
                "host", brand.host(),
                "state", StubProvider.query(url).get("state"),
                "code", PROVIDER.authorize(url, account, email, change),
                "browserToken", started.text("browserToken"));
    }

    private String register(
            IdentityStack.Brand brand, String account, String email, Consumer<StubProvider.Token> change) {
        var first = stack.post("/federated/complete", callback(brand, null, account, email, change));
        var accepted = stack.post(
                "/federated/registrations",
                body("host", brand.host(), "token", first.text("challenge"), "acceptTerms", true));
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        return accepted.text("handle");
    }

    private static String account() {
        return "account-" + UUID.randomUUID();
    }

    private IdentityStack.Response enrol(IdentityStack.Brand brand, String handle) {
        return stack.post("/factors/totp", body("handle", handle, "host", brand.host()));
    }

    /** The handle of a second sign-in: the session of the terms never counts as recent. */
    private String signedIn(Consumer<StubProvider.Token> change) {
        var brand = google();
        String account = account();
        String address = email();
        String first = register(brand, account, address, change);
        assertThat(enrol(brand, first).code()).isEqualTo("STEP_UP_REQUIRED");
        var again = stack.post("/federated/complete", callback(brand, null, account, address, change));
        return enrol(brand, again.text("handle")).code();
    }

    @Test
    void aProviderSignInIsRecentOnlyWithAProofOfItsTime() {
        long now = IdentityStack.CLOCK.instant().getEpochSecond();
        assertThat(signedIn(token -> {})).isEqualTo("STEP_UP_REQUIRED");
        assertThat(signedIn(t -> t.claims.put("auth_time", now - 3_600))).isEqualTo("STEP_UP_REQUIRED");
        // Enrolment starts: the answer carries no refusal.
        assertThat(signedIn(t -> t.claims.put("auth_time", now))).isEmpty();
    }

    @Test
    void aMailLinkAuthenticatesTheSessionThatAskedForIt() {
        var brand = google();
        String address = email();
        String account = account();
        String handle = register(brand, account, address, token -> {});
        var other = stack.post("/federated/complete", callback(brand, null, account, address, token -> {}));

        assertThat(stack.post("/sessions/confirmation", body("handle", handle, "host", brand.host()))
                        .status())
                .isEqualTo(200);
        String token = mail(address, "CONFIRM", 0).token();
        assertThat(stack.post(
                                "/sessions/confirmation/completion",
                                body("handle", other.text("handle"), "host", brand.host(), "token", token))
                        .code())
                .isEqualTo("TOKEN_INVALID");
        assertThat(stack.post("/sessions/confirmation", body("handle", handle, "host", brand.host()))
                        .status())
                .isEqualTo(200);
        var confirmed = stack.post(
                "/sessions/confirmation/completion",
                body(
                        "handle",
                        handle,
                        "host",
                        brand.host(),
                        "token",
                        mail(address, "CONFIRM", 1).token()));
        assertThat(confirmed.status()).as(confirmed.body().toString()).isEqualTo(200);
        assertThat(enrol(brand, confirmed.text("handle")).status()).isEqualTo(200);
    }

    @Test
    void anUnverifiedAddressOfTheProviderAsksForNoLink() {
        var brand = google();
        String address = stack.player(brand);
        var answer = stack.post(
                "/federated/complete",
                callback(brand, null, account(), address, t -> t.claims.put("email_verified", false)));
        assertThat(answer.text("status")).as(answer.body().toString()).isEqualTo("TERMS_REQUIRED");
    }

    @Test
    void everyChangeOfAMethodVoidsTokensAndRaisesTheCredentialVersion() {
        var brand = google();
        String address = stack.player(brand);
        UUID subject = UUID.fromString(subjectOf(address));
        String session = stack.session(brand, address);

        // Link.
        long version = version(subject);
        pendingRecovery(brand, address, 0);
        assertThat(stack.post("/federated/complete", callback(brand, session, account(), address, token -> {}))
                        .status())
                .isEqualTo(200);
        version = changed(subject, version);
        // Unlink.
        pendingRecovery(brand, address, 1);
        String identity = stack.post("/methods", body("handle", session, "host", brand.host()))
                .body()
                .path("identities")
                .get(0)
                .path("identityId")
                .asString("");
        assertThat(stack.post("/methods/unlink", body("handle", session, "host", brand.host(), "identityId", identity))
                        .status())
                .isEqualTo(200);
        version = changed(subject, version);
        assertThat(mail(address, "METHOD_CHANGED", 1).token()).isEmpty();
        // Enrolment of a factor.
        pendingRecovery(brand, address, 2);
        Factor factor = Factor.enrol(stack, brand, address, session);
        version = changed(subject, version);
        // Removal of the factor.
        IdentityStack.asOwner("INSERT INTO one_time_token (digest, purpose, subject_id, credential_version, epoch, "
                + "expires_at) SELECT '" + TenancyStack.sha(UUID.randomUUID().toString()) + "', 'RECOVER', id, "
                + "credential_version, (SELECT epoch FROM security_epoch), now() + interval '1 hour' FROM subject "
                + "WHERE id = '" + subject + "'");
        assertThat(stack.post(
                                "/factors/totp/removal",
                                body("handle", factor.handle(), "host", brand.host(), "code", factor.next()))
                        .status())
                .isEqualTo(200);
        changed(subject, version);
    }

    @Test
    void theRemovalOfThePasswordIsNotified() {
        var brand = google();
        String address = stack.player(brand);
        String session = stack.session(brand, address);
        assertThat(stack.post("/federated/complete", callback(brand, session, account(), address, token -> {}))
                        .status())
                .isEqualTo(200);
        assertThat(mail(address, "METHOD_CHANGED", 0).token()).isEmpty();
        assertThat(stack.post("/methods/password/removal", body("handle", session, "host", brand.host()))
                        .status())
                .isEqualTo(200);
        assertThat(mail(address, "METHOD_CHANGED", 1).token()).isEmpty();
    }

    @Test
    void aFaultAfterTheStateIsUsedLeavesNothingAndANewFlowWorks() {
        var brand = google();
        String account = account();
        var callback = callback(brand, null, account, email(), token -> {});
        IdentityStack.asOwner(
                "CREATE FUNCTION test_fault() RETURNS trigger LANGUAGE plpgsql AS "
                        + "$$ BEGIN RAISE EXCEPTION 'synthetic fault'; END $$",
                "CREATE TRIGGER test_fault BEFORE INSERT ON external_identity FOR EACH ROW "
                        + "EXECUTE FUNCTION test_fault()");
        long subjects = count("SELECT count(*) FROM subject");
        try {
            assertThat(stack.post("/federated/complete", callback).status()).isGreaterThanOrEqualTo(500);
        } finally {
            IdentityStack.asOwner("DROP TRIGGER test_fault ON external_identity", "DROP FUNCTION test_fault()");
        }
        assertThat(count("SELECT count(*) FROM subject")).isEqualTo(subjects);
        assertThat(stack.post("/federated/complete", callback).code()).isEqualTo("SIGN_IN_AGAIN");
        assertThat(stack.post("/federated/complete", callback(brand, null, account, email(), token -> {}))
                        .text("status"))
                .isEqualTo("TERMS_REQUIRED");
    }

    @Test
    void aSlowProviderIsGivenUpAndHoldsNobodyElse() throws Exception {
        var brand = google();
        String local = stack.player(brand);
        var callback = callback(brand, null, account(), email(), token -> {});
        PROVIDER.delayMillis = 6_000;
        try {
            var answers = Factor.together(2, i -> {
                long start = System.nanoTime();
                var answer =
                        i == 0 ? stack.post("/federated/complete", callback) : stack.signIn(brand, local, PASSWORD);
                return Map.entry(answer, Duration.ofNanos(System.nanoTime() - start));
            });
            assertThat(answers.get(0).getKey().code()).isEqualTo("PROVIDER_UNAVAILABLE");
            assertThat(answers.get(0).getValue()).isLessThan(Duration.ofSeconds(6));
            assertThat(answers.get(1).getKey().status()).isEqualTo(200);
            assertThat(answers.get(1).getValue()).isLessThan(Duration.ofSeconds(3));
        } finally {
            PROVIDER.delayMillis = 0;
        }
    }

    @Test
    void containmentsAreLimitedForEachCallerAndTheActorIsTheWorkload() {
        IdentityStack.CLOCK.advance(Duration.ofHours(2));
        IdentityStack.awaitDirectory();
        var brand = IdentityStack.brand();
        int refused = 0;
        UUID first = null;
        for (int i = 0; i < 4; i++) {
            UUID subject = UUID.fromString(subjectOf(stack.player(brand)));
            first = first == null ? subject : first;
            var answer = IdentityStack.call(
                    stack.service,
                    IdentityStack.SECURITY,
                    "POST",
                    "/subjects/containment",
                    body("subjectId", subject, "action", "LOCK", "source", IdentityStack.source()));
            refused += answer.code().equals("TRY_LATER") ? 1 : 0;
        }
        assertThat(refused).isOne();
        assertThat(count(
                        "SELECT count(*) FROM refusal_count WHERE reason = 'CONTAINMENT_LIMIT' AND minute > ?",
                        java.sql.Timestamp.from(IdentityStack.CLOCK.instant().minus(Duration.ofHours(1)))))
                .isPositive();
        long version = count(
                "SELECT aggregate_version FROM fact WHERE aggregate_id = ? AND event_type = 'SubjectLocked'", first);
        long epoch = count("SELECT epoch FROM fact WHERE aggregate_id = ? AND event_type = 'SubjectLocked'", first);
        assertThat(IdentityStack.value(
                        "SELECT actor_kind || ':' || actor_id || ':' || tenant_id || ':' || event_id FROM fact "
                                + "WHERE aggregate_id = ? AND event_type = 'SubjectLocked'",
                        first))
                .isEqualTo("WORKLOAD:security:" + brand.tenant() + ":"
                        + DerivedId.of(
                                "identity-fact/1",
                                "identity",
                                brand.tenant().toString(),
                                "Subject",
                                first.toString(),
                                "SubjectLocked",
                                Long.toString(version),
                                Long.toString(epoch)));
    }

    /** A flood: what grows with each refused attempt, and the timing. The figures are printed for the evidence. */
    @Test
    void aFloodGrowsNeitherAttemptsNorAuditWithoutBound() {
        var brand = IdentityStack.brand();
        String source = "198.18.77.7";
        for (int i = 0; i < 5; i++) {
            stack.signIn(brand, email(), "a wrong pass phrase", source, null, null);
        }
        try (var limited = IdentityStack.start(1, "--ebenyra.identity.limits.source-failures=5")) {
            IdentityStack.pause(1_000);
            long attempts = count("SELECT count(*) FROM attempt");
            long audit = count("SELECT count(*) FROM auth_audit");
            long memory = used();
            long[] millis = new long[100];
            for (int i = 0; i < millis.length; i++) {
                long start = System.nanoTime();
                var answer = IdentityStack.call(
                        limited,
                        IdentityStack.EDGE,
                        "POST",
                        "/sessions",
                        body("host", brand.host(), "email", email(), "password", "a wrong phrase", "source", source));
                millis[i] = (System.nanoTime() - start) / 1_000_000;
                assertThat(answer.code()).isEqualTo("TRY_LATER");
            }
            long growth = used() - memory;
            java.util.Arrays.sort(millis);
            LOG.warn("flood: requests=100 attempts+=" + (count("SELECT count(*) FROM attempt") - attempts)
                    + " audit+=" + (count("SELECT count(*) FROM auth_audit") - audit) + " heap+=" + growth / 1_048_576
                    + "MiB p50=" + millis[50] + "ms p99=" + millis[99] + "ms");
            assertThat(count("SELECT count(*) FROM attempt")).isEqualTo(attempts);
            assertThat(count("SELECT count(*) FROM auth_audit")).isEqualTo(audit);
        }
    }

    /** Somebody who has proven nothing adds nothing that stays for ever, on any route that redeems something. */
    @Test
    void refusedRedemptionsAreCountedAndAreLimitedForEachSourceOnEveryRoute() {
        var brand = google();
        var local = IdentityStack.brand();
        Map<String, Map<String, Object>> routes = new java.util.LinkedHashMap<>();
        routes.put("/sessions/factor", body("host", local.host(), "challenge", "none", "code", "000000"));
        routes.put("/sessions/passkey", body("challenge", "none", "credential", "{}"));
        routes.put(
                "/federated/complete",
                body("host", brand.host(), "state", "none", "code", "none", "browserToken", "none"));
        routes.put("/federated/registrations", body("host", brand.host(), "token", "none", "acceptTerms", true));
        routes.put(
                "/verifications",
                body("host", local.host(), "token", "none", "password", PASSWORD, "acceptTerms", true));
        routes.put("/recoveries/completions", body("host", local.host(), "token", "none", "password", PASSWORD));
        routes.put("/invitations/acceptance", body("token", "none", "password", PASSWORD, "code", "000000"));
        try (var limited = IdentityStack.start(1, "--ebenyra.identity.limits.source-failures=5")) {
            IdentityStack.pause(1_000);
            long audit = count("SELECT count(*) FROM auth_audit");
            routes.forEach((path, request) -> {
                String source = IdentityStack.source();
                request.put("source", source);
                long attempts = count("SELECT count(*) FROM attempt");
                for (int i = 0; i < 12; i++) {
                    var answer = IdentityStack.call(limited, IdentityStack.EDGE, "POST", path, request);
                    assertThat(answer.status()).as(path + " " + answer.body()).isBetween(400, 503);
                    assertThat(answer.code().equals("TRY_LATER"))
                            .as(path + " " + i + " " + answer.body())
                            .isEqualTo(i >= 5);
                }
                assertThat(count("SELECT count(*) FROM attempt")).as(path).isEqualTo(attempts + 5);
            });
            assertThat(count("SELECT count(*) FROM auth_audit")).isEqualTo(audit);
        }
    }

    /** A person of the provider who must enrol, without a time of authentication from the provider. */
    @Test
    void aProviderOnlyPlayerOfABookWithAFactorConfirmsByMailAndEnrols() {
        var brand = IdentityStack.brand(
                IdentityStack.GOOGLE_TENANT,
                IdentityStack.GOOGLE_REALM,
                Map.of(
                        "policy.value.auth.sign-in-methods", "google",
                        "policy.value.auth.minimum-assurance", "AAL2"));
        String address = email();
        String handle = register(brand, account(), address, token -> {});
        assertThat(enrol(brand, handle).code()).isEqualTo("STEP_UP_REQUIRED");

        assertThat(stack.post("/sessions/confirmation", body("handle", handle, "host", brand.host()))
                        .status())
                .isEqualTo(200);
        var confirmed = stack.post(
                "/sessions/confirmation/completion",
                body(
                        "handle",
                        handle,
                        "host",
                        brand.host(),
                        "token",
                        mail(address, "CONFIRM", 0).token()));
        assertThat(confirmed.status()).as(confirmed.body().toString()).isEqualTo(200);
        String restricted = confirmed.text("handle");

        // Still a session that may only enrol.
        assertThat(stack.current(brand, restricted, false).code()).isEqualTo("ENROLMENT_REQUIRED");
        assertThat(stack.post("/methods", body("handle", restricted, "host", brand.host()))
                        .status())
                .isNotEqualTo(200);
        Factor factor = Factor.enrol(stack, brand, address, restricted);
        assertThat(stack.current(brand, factor.handle(), false).status()).isEqualTo(200);
    }

    private static long used() {
        System.gc();
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    private void pendingRecovery(IdentityStack.Brand brand, String address, int index) {
        stack.post("/recoveries", body("host", brand.host(), "email", address));
        mail(address, "RECOVER", index);
    }

    private static long version(UUID subject) {
        return count("SELECT credential_version FROM subject WHERE id = ?", subject);
    }

    private static long changed(UUID subject, long before) {
        assertThat(version(subject)).isGreaterThan(before);
        assertThat(count(
                        "SELECT count(*) FROM one_time_token WHERE subject_id = ? AND purpose = 'RECOVER' "
                                + "AND consumed_at IS NULL",
                        subject))
                .isZero();
        return version(subject);
    }
}
