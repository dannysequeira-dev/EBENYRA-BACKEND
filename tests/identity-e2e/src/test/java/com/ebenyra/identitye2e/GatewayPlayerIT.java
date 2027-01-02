package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.PlayerStack.body;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * A player through the real gateway, S02 and S03: sign-in, exchange, command and revocation (A-AUT-16, A-PLY-04,
 * A-PLY-07). The directory of S01 is a stand-in for S02 and S03.
 */
class GatewayPlayerIT {

    private static final String WITNESS = "synthetic-players-witness-token";
    private static final String SESSION = "__Host-ebenyra-player";
    private static final String ACCOUNT = "/player/v1/me/account";
    private static final JointIT.Link TO_S03 = new JointIT.Link();

    private static ConfigurableApplicationContext identity;
    private static ConfigurableApplicationContext players;
    private static ConfigurableApplicationContext gateway;

    @BeforeAll
    static void start() {
        PlayerStack.shared();
        PlayerStack.PEERS.identityDown = true;
        IdentityStack.shared();
        IdentityStack.DIRECTORY.down = false;
        identity = IdentityStack.start(
                1,
                GatewayFixture.presenting(
                        "--EBENYRA_PLAYER_ACCOUNT_URL=" + TO_S03.url(),
                        "--EBENYRA_PLAYER_ACCOUNT_TOKEN=" + PlayerStack.S02,
                        "--EBENYRA_CALLER_PLAYER_ACCOUNT_SHA256=" + TenancyStack.sha(WITNESS),
                        "--ebenyra.auth.callers.api-gateway.permissions=identity:evaluate,identity:edge"));
        String url = "http://localhost:" + identity.getEnvironment().getProperty("local.server.port");
        players = PlayerStack.start(
                1,
                "--EBENYRA_IDENTITY_URL=" + url,
                "--EBENYRA_IDENTITY_TOKEN=" + WITNESS,
                "--EBENYRA_CALLER_EDGE_SHA256=" + TenancyStack.sha(IdentityStack.GATEWAY),
                "--ebenyra.delegated-context.jwks-url=" + url + "/internal/v1/identity/jwks",
                "--ebenyra.delegated-context.jwks-token=" + WITNESS);
        TO_S03.target = TenancyStack.url(players);
        gateway = GatewayFixture.start(url, null, TenancyStack.url(players));
    }

    @AfterAll
    static void stop() {
        gateway.close();
        players.close();
        identity.close();
        PlayerStack.asOwner("UPDATE identity_witness SET epoch = 0, number = 0, digest = '', strikes = 0, "
                + "flagged_at = NULL, facts_epoch = 0, facts_position = 0");
        PlayerStack.PEERS.identityDown = false;
    }

    private static IdentityStack.Brand book() {
        IdentityStack.Brand brand = IdentityStack.brand();
        PlayerStack.publish(brand.tenant(), brand.realm(), brand.book(), "ACTIVE", "true");
        return brand;
    }

    private static String signIn(IdentityStack.Brand brand, String email) {
        var answer = GatewayFixture.send(
                gateway,
                brand.host(),
                "/player/v1/auth/sessions",
                null,
                Map.of("email", email, "password", IdentityStack.PASSWORD));
        assertThat(answer.status()).as(answer.body().toString()).isEqualTo(200);
        assertThat(answer.body().has("handle")).isFalse();
        return SESSION + "=" + answer.cookie(SESSION);
    }

    private static Map<String, Object> joining() {
        Map<String, Object> request = body("acceptTerms", true, "termsVersion", PlayerStack.TERMS);
        request.remove("reason");
        return request;
    }

    @Test
    void aPlayerSignsInJoinsAndLosesTheWayInWhenTheSessionEnds() {
        var brand = book();
        var other = book();
        String cookie = signIn(brand, IdentityStack.shared().player(brand));

        var joined = GatewayFixture.send(gateway, brand.host(), ACCOUNT, cookie, joining());
        assertThat(joined.status()).as(joined.body().toString()).isEqualTo(200);
        var read = GatewayFixture.send(gateway, brand.host(), ACCOUNT, cookie, null);
        assertThat(read.status()).as(read.body().toString()).isEqualTo(200);
        assertThat(read.text("accountId")).isEqualTo(joined.text("accountId"));

        // A-PLY-07: a handle of one brand is nothing at another.
        var elsewhere = GatewayFixture.send(gateway, other.host(), ACCOUNT, cookie, null);
        assertThat(elsewhere.status() + " " + elsewhere.code()).isEqualTo("401 UNAUTHENTICATED");

        assertThat(GatewayFixture.send(gateway, brand.host(), "/player/v1/me/sessions/sign-out", cookie, Map.of())
                        .cookie(SESSION))
                .isEmpty();
        assertThat(GatewayFixture.send(gateway, brand.host(), ACCOUNT, cookie, null)
                        .status())
                .isEqualTo(401);
    }

    @Test
    void aLockAtTheAuthorityRefusesTheNextChange() {
        var brand = book();
        String email = IdentityStack.shared().player(brand);
        String cookie = signIn(brand, email);
        assertThat(GatewayFixture.send(gateway, brand.host(), ACCOUNT, cookie, joining())
                        .status())
                .isEqualTo(200);

        var locked = IdentityStack.call(
                identity,
                IdentityStack.SECURITY,
                "POST",
                "/subjects/containment",
                Map.of("subjectId", UUID.fromString(IdentityStack.subjectOf(email)), "action", "LOCK"));
        assertThat(locked.status()).isEqualTo(200);

        var refused = GatewayFixture.send(gateway, brand.host(), ACCOUNT + "/protection", cookie, body());
        assertThat(refused.status()).as(refused.body().toString()).isEqualTo(401);
    }

    /** D012-16: nothing without a session unless the book allows public browsing, and then only that read. */
    @Test
    void anonymousReadingFollowsThePolicyOfTheBook() {
        var closed = book();
        var open = IdentityStack.brand(Map.of("policy.value.access.public-browsing", "true"));

        assertThat(anonymous(closed, "experience:read").status()).isEqualTo(403);
        assertThat(anonymous(open, "account:self.read").status()).isEqualTo(403);
        var permitted = anonymous(open, "experience:read");
        assertThat(permitted.status()).as(permitted.body().toString()).isEqualTo(200);
        String claims = new String(
                java.util.Base64.getUrlDecoder()
                        .decode(permitted.text("context").split("\\.")[1]),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(claims).contains("\"principalKind\":\"ANONYMOUS\"", "\"sub\":\"anonymous\"");
    }

    private static IdentityStack.Response anonymous(IdentityStack.Brand brand, String permission) {
        return IdentityStack.call(
                identity,
                IdentityStack.GATEWAY,
                "POST",
                "/evaluations",
                Map.of(
                        "host", brand.host(),
                        "target", "experience-query",
                        "required", java.util.List.of(permission),
                        "scopeKind", "BOOK",
                        "tenantId", brand.tenant(),
                        "bookId", brand.book(),
                        "accessClass", "READ"));
    }

    /** The record of decisions keeps no hash that a copy of it could be checked against. */
    @Test
    void theRecordedRequestHashIsAnHmacUnderAVersionedKey() {
        var brand = book();
        String cookie = signIn(brand, IdentityStack.shared().player(brand));
        GatewayFixture.send(gateway, brand.host(), ACCOUNT, cookie, joining());

        assertThat(IdentityStack.value(
                        "SELECT request_hash FROM decision WHERE tenant_id = ? AND operation = 's03.account.join'",
                        brand.tenant()))
                .matches("hmac1:[0-9a-f]{64}");
    }

    /** A session that may only enrol is told so, keeps its cookie and enrols. */
    @Test
    void aPlayerWhoMustEnrolReachesEnrolmentWithTheSameSession() {
        var brand = IdentityStack.brand(Map.of("policy.value.auth.minimum-assurance", "AAL2"));
        String cookie = signIn(brand, IdentityStack.shared().player(brand));

        var session = GatewayFixture.send(gateway, brand.host(), "/player/v1/me/session", cookie, null);
        assertThat(session.status() + " " + session.code()).isEqualTo("403 ENROLMENT_REQUIRED");
        assertThat(session.cookies()).isEmpty();

        var enrolment = GatewayFixture.send(gateway, brand.host(), "/player/v1/auth/factors/totp", cookie, Map.of());
        assertThat(enrolment.status()).as(enrolment.body().toString()).isEqualTo(200);
    }
}
