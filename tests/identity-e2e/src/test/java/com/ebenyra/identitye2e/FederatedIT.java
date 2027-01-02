package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.Factor.together;
import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.PROVIDER;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Sign-in and linking at the synthetic provider (A-AUT-02 to 05, 08, 09). */
class FederatedIT {

    private final IdentityStack stack = IdentityStack.shared();

    private static IdentityStack.Brand brand() {
        return IdentityStack.brand(
                IdentityStack.GOOGLE_TENANT,
                IdentityStack.GOOGLE_REALM,
                Map.of("policy.value.auth.sign-in-methods", "local,google"));
    }

    private static String account() {
        return "account-" + UUID.randomUUID();
    }

    /** The callback as the edge would send it. */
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
        assertThat(StubProvider.query(url).get("redirect_uri"))
                .isEqualTo("https://" + brand.host() + "/player/v1/auth/federated/callback");
        return body(
                "host", brand.host(),
                "state", StubProvider.query(url).get("state"),
                "code", PROVIDER.authorize(url, account, email, change),
                "browserToken", started.text("browserToken"));
    }

    private IdentityStack.Response signIn(IdentityStack.Brand brand, String account, String email) {
        return stack.post("/federated/complete", callback(brand, null, account, email, FederatedIT::justNow));
    }

    private static void justNow(StubProvider.Token token) {
        token.claims.put("auth_time", IdentityStack.CLOCK.instant().getEpochSecond());
    }

    private String register(IdentityStack.Brand brand, String account, String email) {
        var first = signIn(brand, account, email);
        assertThat(first.text("status")).as(first.body().toString()).isEqualTo("TERMS_REQUIRED");
        var accepted = stack.post(
                "/federated/registrations",
                body("host", brand.host(), "token", first.text("challenge"), "acceptTerms", true));
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        return accepted.text("handle");
    }

    private static long identities(String account) {
        return count("SELECT count(*) FROM external_identity WHERE external_subject = ?", account);
    }

    @Test
    void aNewPersonAcceptsTheTermsAndSignsInAgainByIssuerAndSubject() {
        var brand = brand();
        String account = account();
        String handle = register(brand, account, email());
        String first = stack.current(brand, handle, false).text("subjectId");

        // The address at the provider changed: it is the same subject.
        var again = signIn(brand, account, email());
        assertThat(again.text("status")).isEqualTo("SIGNED_IN");
        assertThat(again.body().path("session").path("subjectId").asString("")).isEqualTo(first);
        assertThat(count("SELECT count(*) FROM password_credential WHERE subject_id = ?", UUID.fromString(first)))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND event_type = 'IdentityCreated' "
                                + "AND tenant_id = ?",
                        UUID.fromString(first),
                        brand.tenant()))
                .isOne();
        // The only method stays. The session of the terms proves no time at the provider; a sign-in with auth_time
        // does.
        handle = again.text("handle");
        var listed = stack.post("/methods", body("handle", handle, "host", brand.host()));
        String identity =
                listed.body().path("identities").get(0).path("identityId").asString("");
        assertThat(stack.post("/methods/unlink", body("handle", handle, "host", brand.host(), "identityId", identity))
                        .code())
                .isEqualTo("LAST_METHOD");
    }

    @Test
    void aTokenThatIsNotExactlyRightCreatesNothing() {
        var brand = brand();
        long now = System.currentTimeMillis() / 1000;
        Map<String, Consumer<StubProvider.Token>> wrong = new LinkedHashMap<>();
        wrong.put("issuer", t -> t.claims.put("iss", "http://elsewhere.synthetic.test"));
        wrong.put("audience", t -> t.claims.put("aud", "another-client"));
        wrong.put("authorized party", t -> {
            t.claims.put("aud", List.of(StubProvider.CLIENT, "another-client"));
            t.claims.put("azp", "another-client");
        });
        wrong.put("signature", t -> t.foreignKey = true);
        wrong.put("algorithm", t -> t.hmac = true);
        wrong.put("expiry", t -> {
            t.claims.put("iat", now - 900);
            t.claims.put("exp", now - 600);
        });
        wrong.put("no expiry", t -> t.claims.remove("exp"));
        wrong.put("nonce", t -> t.claims.put("nonce", "another"));
        wrong.put("no nonce", t -> t.claims.remove("nonce"));
        wrong.put("no subject", t -> t.claims.remove("sub"));
        wrong.forEach((name, change) -> {
            String account = account();
            var answer = stack.post("/federated/complete", callback(brand, null, account, email(), change));
            assertThat(answer.code()).as(name).isEqualTo("SIGN_IN_REFUSED");
            assertThat(identities(account)).as(name).isZero();
        });
    }

    @Test
    void theStateBelongsToOneBrowserHostAndUse() {
        var brand = brand();
        var other = brand();
        for (String[] change : new String[][] {
            {"state", "another"}, {"browserToken", "another"}, {"browserToken", null}, {"host", other.host()}
        }) {
            var callback = callback(brand, null, account(), email(), token -> {});
            var changed = new LinkedHashMap<>(callback);
            if (change[1] == null) {
                changed.remove(change[0]);
            } else {
                changed.put(change[0], change[1]);
            }
            assertThat(stack.post("/federated/complete", changed).code())
                    .as(change[0])
                    .isEqualTo("SIGN_IN_AGAIN");
        }
        var callback = callback(brand, null, account(), email(), token -> {});
        assertThat(stack.post("/federated/complete", callback).status()).isEqualTo(200);
        assertThat(stack.post("/federated/complete", callback).code()).isEqualTo("SIGN_IN_AGAIN");
        // A code of another flow does not pass the verifier of this one.
        var one = callback(brand, null, account(), email(), token -> {});
        var two = new LinkedHashMap<>(callback(brand, null, account(), email(), token -> {}));
        two.put("code", one.get("code"));
        assertThat(stack.post("/federated/complete", two).code()).isEqualTo("SIGN_IN_REFUSED");
    }

    @Test
    void parallelCallbacksMakeOneIdentityAndOneSession() throws Exception {
        var brand = brand();
        String account = account();
        var callback = callback(brand, null, account, email(), token -> {});

        var answers = together(4, i -> stack.post("/federated/complete", callback));

        assertThat(answers).filteredOn(r -> r.status() == 200).hasSize(1);
        assertThat(answers).filteredOn(r -> r.code().equals("SIGN_IN_AGAIN")).hasSize(3);
        assertThat(identities(account)).isOne();

        // Two flows of one new account at the same time make one subject.
        String second = account();
        var first = callback(brand, null, second, email(), token -> {});
        var other = callback(brand, null, second, email(), token -> {});
        var both = together(2, i -> stack.post("/federated/complete", i == 0 ? first : other));
        assertThat(both).extracting(IdentityStack.Response::status).containsExactly(200, 200);
        assertThat(identities(second)).isOne();

        String third = account();
        register(brand, third, email());
        var repeated = callback(brand, null, third, email(), token -> {});
        var sessions = together(3, i -> stack.post("/federated/complete", repeated));
        assertThat(sessions).filteredOn(r -> r.status() == 200).hasSize(1);
    }

    @Test
    void withTheProviderDownNothingIsCreatedAndOtherMethodsWork() {
        var brand = brand();
        String local = stack.player(brand);
        String account = account();
        var callback = callback(brand, null, account, email(), token -> {});
        PROVIDER.down = true;
        try {
            // The state is consumed before the exchange fails: the person starts again and nothing exists.
            assertThat(stack.post("/federated/complete", callback).code()).isEqualTo("PROVIDER_UNAVAILABLE");
            assertThat(identities(account)).isZero();
            assertThat(stack.signIn(brand, local, PASSWORD).status()).isEqualTo(200);
        } finally {
            PROVIDER.down = false;
        }
        assertThat(stack.post("/federated/complete", callback).code()).isEqualTo("SIGN_IN_AGAIN");
        assertThat(signIn(brand, account, email()).status()).isEqualTo(200);
        // A new signing key is read when a token names it.
        PROVIDER.rotateKey();
        assertThat(signIn(brand, account(), email()).status()).isEqualTo(200);

        var unconfigured = IdentityStack.brand(Map.of("policy.value.auth.sign-in-methods", "local,google"));
        assertThat(stack.post("/federated/start", body("host", unconfigured.host(), "purpose", "LOGIN"))
                        .code())
                .isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(stack.post("/federated/start", body("purpose", "LOGIN")).code())
                .isEqualTo("NOT_ALLOWED");
        assertThat(stack.post(
                                "/federated/start",
                                body("host", IdentityStack.brand().host(), "purpose", "LOGIN"))
                        .code())
                .isEqualTo("NOT_ALLOWED");
    }

    @Test
    void anEqualAddressNeverLinksAndAnAccountInUseIsRefused() {
        var brand = brand();
        String email = stack.player(brand);
        String account = account();

        assertThat(signIn(brand, account, email).code()).isEqualTo("LINK_REQUIRED");
        assertThat(identities(account)).isZero();

        String session = stack.session(brand, email);
        var linked = stack.post("/federated/complete", callback(brand, session, account, email(), token -> {}));
        assertThat(linked.text("status")).as(linked.body().toString()).isEqualTo("LINKED");
        assertThat(mail(email, "METHOD_CHANGED", 0).token()).isEmpty();
        assertThat(signIn(brand, account, email())
                        .body()
                        .path("session")
                        .path("subjectId")
                        .asString(""))
                .isEqualTo(subjectOf(email));

        String second = stack.player(brand);
        String secondSession = stack.session(brand, second);
        assertThat(stack.post("/federated/complete", callback(brand, secondSession, account, email(), token -> {}))
                        .code())
                .isEqualTo("IDENTITY_IN_USE");

        // The session that asked to link must still live when the callback arrives.
        var pending = callback(brand, secondSession, account(), email(), token -> {});
        stack.post("/sessions/sign-out", body("handle", secondSession, "host", brand.host()));
        assertThat(stack.post("/federated/complete", pending).code()).isEqualTo("SESSION_INVALID");
    }

    @Test
    void twoParallelRemovalsLeaveOneMethod() throws Exception {
        var brand = brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        assertThat(stack.post("/federated/complete", callback(brand, session, account(), email(), token -> {}))
                        .status())
                .isEqualTo(200);
        String identity = stack.post("/methods", body("handle", session, "host", brand.host()))
                .body()
                .path("identities")
                .get(0)
                .path("identityId")
                .asString("");

        var answers = together(
                2,
                i -> i == 0
                        ? stack.post(
                                "/methods/unlink",
                                body("handle", session, "host", brand.host(), "identityId", identity))
                        : stack.post("/methods/password/removal", body("handle", session, "host", brand.host())));

        assertThat(answers).filteredOn(r -> r.status() == 200).hasSize(1);
        assertThat(answers).filteredOn(r -> r.code().equals("LAST_METHOD")).hasSize(1);
        UUID subject = UUID.fromString(subjectOf(email));
        assertThat(count("SELECT count(*) FROM password_credential WHERE subject_id = ?", subject)
                        + count("SELECT count(*) FROM external_identity WHERE subject_id = ?", subject))
                .isOne();
    }

    @Test
    void aProviderSignInStillNeedsTheSecondFactor() {
        var brand = brand();
        Factor factor = Factor.enrol(stack, brand);
        String account = account();
        assertThat(stack.post("/federated/complete", callback(brand, factor.handle(), account, email(), token -> {}))
                        .status())
                .isEqualTo(200);

        // Linking needs a recent authentication.
        IdentityStack.CLOCK.advance(java.time.Duration.ofMinutes(11));
        IdentityStack.awaitDirectory();
        assertThat(stack.post(
                                "/federated/start",
                                body("host", brand.host(), "purpose", "LINK", "handle", factor.handle()))
                        .code())
                .isEqualTo("STEP_UP_REQUIRED");

        var answer = signIn(brand, account, email());

        assertThat(answer.text("status")).isEqualTo("FACTOR_REQUIRED");
        assertThat(factor.complete(stack, answer.text("challenge"), factor.next(), null)
                        .status())
                .isEqualTo(200);
    }
}
