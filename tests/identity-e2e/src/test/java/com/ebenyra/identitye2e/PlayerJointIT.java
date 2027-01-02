package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.PlayerStack.body;
import static com.ebenyra.identitye2e.PlayerStack.ok;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The real S02 and the real S03 against each other: S02 asks S03 for the account and signs it into the context, S03
 * verifies with the keys of S02 (A-PLY-03, 04, 06, A-REC-05). The directory of S01 is a stand-in for both.
 */
class PlayerJointIT {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PlayerJointIT.class);

    private static final String IDENTITY_TOKEN = "synthetic-players-witness-token";
    private static final JointIT.Link TO_S03 = new JointIT.Link();

    private static ConfigurableApplicationContext identity;
    private static ConfigurableApplicationContext players;

    @BeforeAll
    static void start() {
        PlayerStack.shared();
        // The instance of the other tests witnesses a stand-in into the same database: it rests meanwhile.
        PlayerStack.PEERS.identityDown = true;
        IdentityStack.shared();
        IdentityStack.DIRECTORY.down = false;
        identity = IdentityStack.start(
                1,
                "--EBENYRA_PLAYER_ACCOUNT_URL=" + TO_S03.url(),
                "--EBENYRA_PLAYER_ACCOUNT_TOKEN=" + PlayerStack.S02,
                "--EBENYRA_CALLER_PLAYER_ACCOUNT_SHA256=" + TenancyStack.sha(IDENTITY_TOKEN),
                "--ebenyra.identity.presenters[api-gateway].targets[player-account]=account:self.read,"
                        + "account:self.join,account:self.update,account:self.protect,account:self.close");
        String url = "http://localhost:" + identity.getEnvironment().getProperty("local.server.port");
        players = PlayerStack.start(
                1,
                "--EBENYRA_IDENTITY_URL=" + url,
                "--EBENYRA_IDENTITY_TOKEN=" + IDENTITY_TOKEN,
                "--EBENYRA_CALLER_EDGE_SHA256=" + TenancyStack.sha(IdentityStack.GATEWAY),
                "--ebenyra.delegated-context.jwks-url=" + url + "/internal/v1/identity/jwks",
                "--ebenyra.delegated-context.jwks-token=" + IDENTITY_TOKEN);
        TO_S03.target = TenancyStack.url(players);
    }

    @AfterAll
    static void stop() {
        players.close();
        identity.close();
        PlayerStack.asOwner("UPDATE identity_witness SET epoch = 0, number = 0, digest = '', strikes = 0, "
                + "flagged_at = NULL, facts_epoch = 0, facts_position = 0");
        PlayerStack.PEERS.identityDown = false;
    }

    /** What S02 answers to the edge for one request of S03. */
    private static IdentityStack.Response evaluate(
            IdentityStack.Brand brand,
            String handle,
            String permission,
            boolean mutate,
            String operation,
            String path,
            byte[] sent,
            String key) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("handle", handle);
        request.put("host", brand.host());
        request.put("target", "player-account");
        request.put("required", List.of(permission));
        request.put("scopeKind", "BOOK");
        request.put("tenantId", brand.tenant());
        request.put("bookId", brand.book());
        request.put("accessClass", mutate ? "MUTATE" : "READ");
        if (mutate) {
            var binding = RequestBinding.of(operation, key, "POST", path, null, sent);
            request.put("operation", binding.operation());
            request.put("operationKey", binding.operationKey());
            request.put("requestHash", binding.requestHash());
        }
        return IdentityStack.call(identity, IdentityStack.GATEWAY, "POST", "/evaluations", request);
    }

    private static PlayerStack.Response join(IdentityStack.Brand brand, String handle) {
        Map<String, Object> request = body("acceptTerms", true, "termsVersion", PlayerStack.TERMS);
        request.remove("reason");
        byte[] sent = TenancyStack.JSON.writeValueAsString(request).getBytes(StandardCharsets.UTF_8);
        String path = PlayerStack.API + "/me";
        var evaluation = evaluate(brand, handle, "account:self.join", true, "s03.account.join", path, sent, (String)
                request.get("idempotencyKey"));
        assertThat(evaluation.status()).as(evaluation.body().toString()).isEqualTo(200);
        return PlayerStack.exchange(
                URI.create(TenancyStack.url(players) + path),
                "POST",
                sent,
                IdentityStack.GATEWAY,
                evaluation.text("context"));
    }

    private static IdentityStack.Response reading(IdentityStack.Brand brand, String handle) {
        return evaluate(brand, handle, "account:self.read", false, null, null, null, null);
    }

    private static PlayerStack.Response me(String context) {
        return PlayerStack.exchange(
                URI.create(TenancyStack.url(players) + PlayerStack.API + "/me"),
                "GET",
                new byte[0],
                IdentityStack.GATEWAY,
                context);
    }

    private static IdentityStack.Brand book() {
        IdentityStack.Brand brand = IdentityStack.brand();
        PlayerStack.publish(brand.tenant(), brand.realm(), brand.book(), "ACTIVE", "true");
        return brand;
    }

    /** A-PLY-03, A-PLY-04 and A-REC-05: signing in creates nothing; S02 states the account that S03 names. */
    @Test
    void signingInOpensNothingAndTheContextNamesTheAccountOfTheBook() {
        var brand = book();
        String email = IdentityStack.shared().player(brand);
        String handle = IdentityStack.shared().session(brand, email);
        UUID subject = UUID.fromString(IdentityStack.subjectOf(email));
        assertThat(PlayerStack.count("SELECT count(*) FROM player_account WHERE subject_id = ?", subject))
                .isZero();
        assertThat(reading(brand, handle).status()).isEqualTo(403);

        String account = ok(join(brand, handle)).text("accountId");
        assertThat(ok(join(brand, handle)).text("accountId")).isEqualTo(account);
        var permitted = reading(brand, handle);
        assertThat(permitted.status()).as(permitted.body().toString()).isEqualTo(200);
        assertThat(ok(me(permitted.text("context"))).text("accountId")).isEqualTo(account);

        TO_S03.down = true;
        try {
            var unavailable = reading(brand, handle);
            assertThat(unavailable.status() + " " + unavailable.code()).isEqualTo("503 ACCOUNT_UNAVAILABLE");
        } finally {
            TO_S03.down = false;
        }
    }

    /** A-PLY-06: locking the identity ends every session at once and changes no account. */
    @Test
    void anIdentityLockEndsTheSessionsAndChangesNoAccount() {
        var brand = book();
        String email = IdentityStack.shared().player(brand);
        String handle = IdentityStack.shared().session(brand, email);
        UUID subject = UUID.fromString(IdentityStack.subjectOf(email));
        ok(join(brand, handle));
        String before =
                PlayerStack.value("SELECT state || ' ' || version FROM player_account WHERE subject_id = ?", subject);

        long started = System.nanoTime();
        var locked = IdentityStack.call(
                identity,
                IdentityStack.SECURITY,
                "POST",
                "/subjects/containment",
                Map.of("subjectId", subject, "action", "LOCK"));
        assertThat(locked.status()).as(locked.body().toString()).isEqualTo(200);
        var refused = reading(brand, handle);
        Duration taken = Duration.ofNanos(System.nanoTime() - started);

        assertThat(refused.status()).isEqualTo(403);
        assertThat(taken).isLessThan(Duration.ofSeconds(5));
        LOG.warn("Identity lock to refused session: {} ms", taken.toMillis());
        assertThat(PlayerStack.value(
                        "SELECT state || ' ' || version FROM player_account WHERE subject_id = ?", subject))
                .isEqualTo(before);
    }
}
