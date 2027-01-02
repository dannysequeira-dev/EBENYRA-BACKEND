package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.sha;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.ebenyra.tradingoperations.TradingOperationsApplication;
import com.ebenyra.tradingoperations.application.FollowService;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.domain.FollowRule;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** S13 with people behind a delegating caller, against its own PostgreSQL database and a synthetic S02. */
class TradingPeopleIT {

    private static final String EDGE = "synthetic-edge-trading-token";
    private static final String BASE = "/internal/v1/trading";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String ALICE = UUID.randomUUID().toString();
    private static final String BORIS = UUID.randomUUID().toString();

    private static CatalogStack stack;
    private static Authority authority;
    private static ConfigurableApplicationContext trading;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        authority = new Authority(stack.tenant, stack.book);
        String scope = stack.tenant + "/" + stack.book;
        String nowhere = "http://127.0.0.1:1";
        List<String> args = new ArrayList<>(List.of(CatalogStack.arguments(
                "trading_operations",
                MarketPublicationIT.WITHOUT_ORM,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scope,
                "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha("synthetic-experience-trading-token"),
                "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + scope,
                "--EBENYRA_CALLER_EDGE_SHA256=" + sha(EDGE),
                "--EBENYRA_PRICING_URL=" + nowhere,
                "--EBENYRA_PRICING_TOKEN=synthetic-trading-token",
                "--EBENYRA_MODELS_URL=" + nowhere,
                "--EBENYRA_MODELS_TOKEN=synthetic-trading-models-token",
                "--EBENYRA_PUBLICATION_URL=" + nowhere,
                "--EBENYRA_PUBLICATION_TOKEN=synthetic-trading-invalidation-token",
                "--EBENYRA_MARKETS_URL=" + nowhere,
                "--EBENYRA_MARKETS_TOKEN=synthetic-trading-markets-token",
                "--EBENYRA_FEED_URL=" + nowhere,
                "--EBENYRA_FEED_TOKEN=synthetic-trading-feed-token",
                "--ebenyra.trading.resume-delay=1h",
                "--ebenyra.following.poll-delay=1h")));
        args.addAll(List.of(authority.keys()));
        trading = TradingOperationsApplication.builder().run(args.toArray(String[]::new));
    }

    @AfterAll
    static void stop() {
        trading.close();
        authority.close();
        stack.close();
    }

    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", stack.tenant.toString());
        body.put("bookId", stack.book.toString());
        for (int i = 0; i < pairs.length; i += 2) {
            body.put((String) pairs[i], pairs[i + 1]);
        }
        return body;
    }

    /** A change as the gateway sends it; a route without a key of its own has the derived one. */
    private static CatalogStack.Response change(
            String resource, String operation, Map<String, Object> body, String person, String... permissions) {
        String path = BASE + resource;
        byte[] sent = CatalogStack.JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        Object key = body.get("idempotencyKey");
        String derived = RequestBinding.derivedKey(
                stack.tenant.toString(),
                stack.book.toString(),
                path,
                String.valueOf(body.getOrDefault("expectedVersion", "")),
                Digests.sha256Hex(sent));
        var binding = RequestBinding.of(operation, key == null ? derived : (String) key, "POST", path, null, sent);
        return send(
                HttpRequest.newBuilder(URI.create(CatalogStack.url(trading) + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(sent)),
                authority.context(
                        "trading-operations",
                        DelegatedContext.PrincipalKind.STAFF,
                        person,
                        Set.of(permissions),
                        binding));
    }

    private static CatalogStack.Response read(String resource, String person) {
        String query = "?tenantId=" + stack.tenant + "&bookId=" + stack.book;
        return send(
                HttpRequest.newBuilder(URI.create(CatalogStack.url(trading) + BASE + resource + query)),
                authority.context(
                        "trading-operations",
                        DelegatedContext.PrincipalKind.STAFF,
                        person,
                        Set.of("trading:read"),
                        null));
    }

    private static CatalogStack.Response send(HttpRequest.Builder request, String context) {
        request.header("Authorization", "Bearer " + EDGE).header(DelegatedContext.HEADER, context);
        try {
            var answer = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new CatalogStack.Response(answer.statusCode(), CatalogStack.JSON.readTree(answer.body()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static long count(String sql, Object... parameters) {
        return CatalogStack.count("trading_operations", sql, parameters);
    }

    /** A-STF-16, A-STF-24: protecting needs the protective permission only, and a receipt is not shared. */
    @Test
    void protectionHistoryAndTheReceiptOfAnotherPerson() {
        var profile = UUID.randomUUID();
        var market = UUID.randomUUID();
        var suspend = body(
                "profileId",
                profile.toString(),
                "marketId",
                market.toString(),
                "suspended",
                true,
                "expectedVersion",
                0,
                "reason",
                "synthetic");
        var done = change("/suspensions", "s13.suspension.set", suspend, ALICE, "trading:protect");
        assertThat(done.status()).as(String.valueOf(done.body())).isEqualTo(200);
        assertThat(change("/suspensions", "s13.suspension.set", suspend, ALICE, "trading:protect")
                        .status())
                .isEqualTo(200);
        assertThat(change("/suspensions", "s13.suspension.set", suspend, BORIS, "trading:protect")
                        .status())
                .isEqualTo(409);
        suspend.put("suspended", false);
        suspend.put("expectedVersion", 1);
        assertThat(change("/suspensions", "s13.suspension.set", suspend, ALICE, "trading:protect")
                        .status())
                .isEqualTo(403);
        assertThat(count(
                        "SELECT count(*) FROM trading_suspension_history WHERE tenant_id = ? AND originator_ref = ?",
                        stack.tenant,
                        ALICE))
                .isOne();

        var register = body(
                "profileId",
                profile.toString(),
                "kind",
                "MAIN",
                "name",
                "synthetic",
                "active",
                true,
                "expectedVersion",
                0,
                "reason",
                "synthetic");
        var registered = change("/line-profiles", "s13.line-profile.set", register, ALICE, "trading:configure");
        assertThat(registered.status()).as(String.valueOf(registered.body())).isEqualTo(200);
        var lock = body(
                "profileId",
                profile.toString(),
                "marketId",
                market.toString(),
                "locked",
                false,
                "expectedRevision",
                0,
                "reason",
                "synthetic");
        assertThat(change("/locks", "s13.lock.set", lock, ALICE, "trading:protect")
                        .status())
                .isEqualTo(403);

        var instruction = body(
                "profileId",
                profile.toString(),
                "idempotencyKey",
                "people-1",
                "reason",
                "synthetic",
                "type",
                "SET_MARKET_PRICES",
                "policyVersion",
                1,
                "markets",
                List.of(Map.of(
                        "marketId",
                        market.toString(),
                        "marketRevision",
                        1,
                        "strategy",
                        "MANUAL",
                        "selections",
                        List.of(Map.of("key", "OUTCOME:OVER", "american", "-110")),
                        "expectedVersion",
                        0)));
        var recorded = change("/instructions", "s13.instruction.create", instruction, ALICE, "trading:instruct");
        assertThat(recorded.status()).as(String.valueOf(recorded.body())).isEqualTo(200);
        var other = change("/instructions", "s13.instruction.create", instruction, BORIS, "trading:instruct");
        assertThat(other.status() + " " + other.code()).isEqualTo("409 IDEMPOTENCY_CONFLICT");
        assertThat(count(
                        "SELECT count(*) FROM trading_transition t JOIN trading_instruction i ON i.id = t.instruction_id"
                                + " WHERE i.tenant_id = ? AND t.originator_ref = ?",
                        stack.tenant,
                        ALICE))
                .isOne();
    }

    /** A-STF-25 in part: takeover appends and touches nothing; a denial then waits for the next one. */
    @Test
    void takeoverAndConfirmationOfARuleOfAWorkload() {
        var scope = new Scope(stack.tenant, stack.book);
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var rule = new FollowRule(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                true,
                new FollowRule.Source(FollowRule.Kind.PROVIDER, "synthetic", "main", null, null, null),
                List.of(),
                1,
                "operations",
                "synthetic",
                now.plusSeconds(3600),
                now);
        trading.getBean(UnitOfWork.class)
                .run(() -> trading.getBean(FollowStore.class).add(scope, rule, null));

        var listed = read("/standing-work", ALICE);
        assertThat(listed.status()).as(String.valueOf(listed.body())).isEqualTo(200);
        var work = listed.body().get("data").get(0);
        assertThat(work.get("state").asString()).isEqualTo("UNATTENDED");

        var takeover = body(
                "reason",
                "synthetic handover",
                "items",
                List.of(Map.of(
                        "kind",
                        "RULE",
                        "profileId",
                        rule.profileId().toString(),
                        "eventId",
                        rule.eventId().toString(),
                        "version",
                        1,
                        "digest",
                        work.get("digest").asString(),
                        "expectedSequence",
                        0)));
        var taken = change(
                "/responsibilities", "s13.responsibility.take", takeover, ALICE, "trading:instruct", "trading:publish");
        assertThat(taken.status()).as(String.valueOf(taken.body())).isEqualTo(200);
        assertThat(taken.body().get("data").get(0).path("refusal").asString("")).isEmpty();
        var again = change(
                "/responsibilities", "s13.responsibility.take", takeover, BORIS, "trading:instruct", "trading:publish");
        assertThat(again.body().get("data").get(0).get("refusal").asString()).isEqualTo("RESPONSIBILITY_CHANGED");
        assertThat(count(
                        "SELECT count(*) FROM trading_follow_rule WHERE tenant_id = ? AND profile_id = ?",
                        stack.tenant,
                        rule.profileId()))
                .isOne();

        authority.standing = "DENIED";
        trading.getBean(FollowService.class).follow();
        authority.standing = "AUTHORIZED";
        var after = read("/standing-work", ALICE).body().get("data").get(0);
        assertThat(after.get("state").asString()).isEqualTo("NEEDS_CONFIRMATION");
        assertThat(after.get("cause").asString()).isEqualTo("AUTHORITY_DENIED");
    }
}
