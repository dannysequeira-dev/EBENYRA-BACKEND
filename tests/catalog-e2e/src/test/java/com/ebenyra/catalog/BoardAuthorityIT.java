package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.CatalogStack.sha;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext.PrincipalKind;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.ebenyra.marketpublication.MarketPublicationApplication;
import com.ebenyra.marketpublication.application.PublicationFence;
import com.ebenyra.marketpublication.application.port.FenceStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * S14 under the publication fence, with people behind the gateway and with the takedown credential (A-FNC-01,
 * A-STF-16, A-STF-20, A-STF-24, A-ORG-02, A-MCH-06). S01 and S02 are stand-ins.
 */
class BoardAuthorityIT {

    private static final String EDGE = "synthetic-edge-token";
    private static final String TAKEDOWN = "synthetic-takedown-token";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static long version = 1;
    private static CatalogStack stack;
    private static Authority authority;
    private static ConfigurableApplicationContext publication;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        authority = new Authority(stack.tenant, stack.book);
        publication = publication();
    }

    private static ConfigurableApplicationContext publication() {
        String scope = stack.tenant + "/" + stack.book;
        List<String> args = new ArrayList<>(List.of(CatalogStack.arguments(
                "market_publication",
                MarketPublicationIT.WITHOUT_ORM,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scope,
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-invalidation-token"),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scope,
                "--EBENYRA_CALLER_PROBABILITY_MODEL_SHA256=" + sha("synthetic-model-invalidation-token"),
                "--EBENYRA_CALLER_PROBABILITY_MODEL_SCOPES=" + scope,
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SHA256=" + sha("synthetic-feed-invalidation-token"),
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SCOPES=" + scope,
                "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha("synthetic-pricing-invalidation-token"),
                "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + scope,
                "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha(ExperienceView.BOARD_TOKEN),
                "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + scope,
                "--EBENYRA_CALLER_EDGE_SHA256=" + sha(EDGE),
                "--EBENYRA_CALLER_TAKEDOWN_SHA256=" + sha(TAKEDOWN),
                "--EBENYRA_CALLER_TAKEDOWN_SCOPES=" + scope,
                "--EBENYRA_CALLER_TAKEDOWN_EXPIRES_AT=" + Instant.now().plus(Duration.ofDays(1)),
                "--EBENYRA_EVENTS_URL=" + CatalogStack.url(stack.events),
                "--EBENYRA_EVENTS_TOKEN=synthetic-publication-token",
                "--EBENYRA_PRICING_URL=http://127.0.0.1:1",
                "--EBENYRA_PRICING_TOKEN=synthetic-publication-token",
                "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                "--EBENYRA_MARKETS_TOKEN=synthetic-publication-token",
                "--EBENYRA_FENCE_ENABLED=true",
                "--EBENYRA_FENCE_BOOKS=" + scope,
                "--EBENYRA_TENANCY_URL=" + authority.url(),
                "--EBENYRA_TENANCY_TOKEN=synthetic-fence-token")));
        args.addAll(List.of(authority.keys()));
        return MarketPublicationApplication.builder().run(args.toArray(String[]::new));
    }

    @AfterAll
    static void stop() {
        publication.close();
        authority.close();
        stack.close();
        // Releasing S14 asks for a credential of every book with a board; other tests must not meet this one.
        CatalogStack.asOwner(
                "market_publication",
                "ALTER TABLE event_board DISABLE TRIGGER event_board_keep; DELETE FROM event_board WHERE tenant_id = '"
                        + stack.tenant + "'; ALTER TABLE event_board ENABLE TRIGGER event_board_keep");
    }

    private static UUID game() {
        String code = "A" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        return new MarketFixtures(stack).game(events, events.sport(code), code).event();
    }

    private static Map<String, Object> intent(String intent, Integer expected) {
        Map<String, Object> command = stack.command("intent", intent);
        if (expected != null) {
            command.put("expectedRevision", expected);
        }
        return command;
    }

    private static CatalogStack.Response set(UUID event, Map<String, Object> command) {
        return post(publication, OPERATIONS, "/internal/v1/board/events/" + event, command);
    }

    /**
     * Until the statement is kept. A command asked before would be answered by the earlier statement, and its receipt
     * would repeat that answer for the same key.
     */
    private static void awaitFence(boolean open) {
        var store = publication.getBean(FenceStore.class);
        Scope scope = new Scope(stack.tenant, stack.book);
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        store.find(scope).map(fence -> fence.open() == open).orElse(false));
    }

    /** The tests share the book, so every new statement has a later number than any before it. */
    private static void states(boolean open) {
        authority.fence = new Authority.Stated(++version, open);
    }

    /** Until the next pull has arrived: a command that is retryable now is answered then. */
    private static CatalogStack.Response eventually(UUID event, Map<String, Object> command, int status) {
        var last = new CatalogStack.Response[1];
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            last[0] = set(event, command);
            assertThat(last[0].status()).as(String.valueOf(last[0].body())).isEqualTo(status);
        });
        return last[0];
    }

    /** A person's request as the gateway sends it: its own token and the context. */
    private static CatalogStack.Response person(
            String method, String path, String query, Map<String, Object> body, String context) {
        var request = HttpRequest.newBuilder(
                        URI.create(CatalogStack.url(publication) + path + (query == null ? "" : query)))
                .header("Authorization", "Bearer " + EDGE);
        if (context != null) {
            request.header(DelegatedContext.HEADER, context);
        }
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(CatalogStack.JSON.writeValueAsString(body)));
        }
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

    private static CatalogStack.Response change(
            String path, String operation, Map<String, Object> body, String subject, String... permissions) {
        byte[] sent = CatalogStack.JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        var binding = RequestBinding.of(operation, (String) body.get("idempotencyKey"), "POST", path, null, sent);
        String context =
                authority.context("market-publication", PrincipalKind.STAFF, subject, Set.of(permissions), binding);
        return person("POST", path, null, body, context);
    }

    @Test
    void theFenceStopsWhatPublishesAndNeverWhatProtects() {
        UUID first = game();
        UUID second = game();
        // Nothing that an earlier test confirmed counts after a start.
        authority.fence = new Authority.Stated(0, false);
        publication.close();
        publication = publication();

        // Unconfirmed is retryable and stored nowhere: the same command succeeds once the owner answers.
        var put = intent("ON_BOARD", 0);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(set(first, put).code()).isEqualTo("FENCE_UNCONFIRMED"));
        assertThat(set(first, put).status()).isEqualTo(503);
        states(true);
        awaitFence(true);
        eventually(first, put, 200);
        eventually(second, intent("ON_BOARD", 0), 200);

        states(false);
        awaitFence(false);
        UUID third = game();
        var refused = eventually(third, intent("ON_BOARD", 0), 409);
        assertThat(refused.body().get("code").asString()).isEqualTo("BOOK_BLOCKED");
        var person = intent("ON_BOARD", 0);
        var byPerson = change("/internal/v1/board/events/" + third, "s14.board.set", person, "p-1", "board:write");
        assertThat(byPerson.status() + " " + byPerson.code()).isEqualTo("409 BOOK_BLOCKED");

        // A blocked book is still taken off, one event or the whole of it, by a person who may only withdraw.
        var off = change(
                "/internal/v1/board/events/" + first,
                "s14.board.set",
                intent("OFF_BOARD", null),
                "p-2",
                "board:read",
                "board:withdraw");
        assertThat(off.status()).as(String.valueOf(off.body())).isEqualTo(200);
        assertThat(count("originator_ref = 'p-2'", first)).isOne();

        var takedown = stack.command();
        var all = change("/internal/v1/board/takedown", "s14.board.takedown", takedown, "p-3", "board:withdraw");
        assertThat(all.status()).as(String.valueOf(all.body())).isEqualTo(200);
        assertThat(all.body().get("takenOff").valueStream().map(node -> node.asString()))
                .contains(second.toString())
                .doesNotContain(first.toString(), third.toString());
        assertThat(all.body().get("failed").isEmpty()).isTrue();
        assertThat(all.body().get("live").get("liveOffers").asInt()).isZero();
        assertThat(count("originator_ref = 'p-3'", second)).isOne();

        // A restart forgets the confirmation, never the row.
        authority.fence = new Authority.Stated(0, false);
        publication.close();
        publication = publication();
        assertThat(set(game(), intent("ON_BOARD", 0)).code()).isEqualTo("FENCE_UNCONFIRMED");
        // An older statement after the restart lifts nothing.
        authority.fence = new Authority.Stated(1, true);
        UUID fourth = game();
        var later = intent("ON_BOARD", 0);
        await().during(Duration.ofSeconds(5))
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(set(fourth, later).code()).isEqualTo("FENCE_UNCONFIRMED"));
        states(true);
        awaitFence(true);
        eventually(fourth, later, 200);
    }

    private static long count(String condition, UUID event) {
        return CatalogStack.count(
                "market_publication",
                "SELECT count(*) FROM event_board_change WHERE tenant_id = ? AND event_id = ? AND " + condition,
                stack.tenant,
                event);
    }

    /** A person reaches only what is listed for people, with the permission of the direction and their own scope. */
    @Test
    void aPersonHasThePermissionsAndTheBookOfTheContextOnly() {
        UUID event = game();
        String read = authority.context("market-publication", PrincipalKind.STAFF, "p-4", Set.of("board:read"), null);
        String path = "/internal/v1/board/events/" + event;

        assertThat(person("GET", path, stack.scopeQuery(), null, read).status()).isEqualTo(200);
        assertThat(person("GET", path, stack.scopeQuery(), null, null).status()).isEqualTo(401);
        assertThat(person("GET", path, "?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID(), null, read)
                        .status())
                .isIn(403, 404);
        assertThat(person("POST", "/internal/v1/board/reconcile", null, stack.command(), read)
                        .status())
                .isEqualTo(401);

        var on = intent("ON_BOARD", 0);
        assertThat(change(path, "s14.board.set", on, "p-4", "board:withdraw").status())
                .isEqualTo(403);
        var readOnly = intent("OFF_BOARD", null);
        assertThat(change(path, "s14.board.set", readOnly, "p-4", "board:read").status())
                .isEqualTo(403);
        var off = intent("OFF_BOARD", null);
        assertThat(change(path, "s14.board.set", off, "p-4", "board:withdraw").status())
                .isEqualTo(200);
        // The receipt of one person is not answered to another.
        assertThat(change(path, "s14.board.set", off, "p-5", "board:withdraw").status())
                .isEqualTo(409);
    }

    /** D012-22: the credential that works while identity is down reads and takes off, and every use is counted. */
    @Test
    void theTakedownCredentialOnlyTakesOffAndIsCounted() {
        states(true);
        awaitFence(true);
        UUID event = game();
        eventually(event, intent("ON_BOARD", 0), 200);
        var meters = publication.getBean(MeterRegistry.class);
        long before =
                Math.round(meters.counter("ebenyra.publication.takedown.uses").count());

        assertThat(post(publication, TAKEDOWN, "/internal/v1/board/events/" + event, intent("ON_BOARD", 1))
                        .status())
                .isEqualTo(403);
        var all = ok(post(publication, TAKEDOWN, "/internal/v1/board/takedown", stack.command()));
        assertThat(all.body().get("takenOff").valueStream().map(node -> node.asString()))
                .contains(event.toString());
        ok(get(publication, TAKEDOWN, "/internal/v1/board/live" + stack.scopeQuery()));

        assertThat(Math.round(meters.counter("ebenyra.publication.takedown.uses")
                                .count())
                        - before)
                .isEqualTo(3);
    }

    /** F012-02: a blocking statement waits for the publication in progress, and that publication is bounded to 3 s. */
    @Test
    void aBlockedStatementWaitsForThePublicationThatHoldsTheRow() throws Exception {
        states(true);
        awaitFence(true);
        eventually(game(), intent("ON_BOARD", 0), 200);
        Scope scope = new Scope(stack.tenant, stack.book);
        var store = publication.getBean(FenceStore.class);
        var work = publication.getBean(UnitOfWork.class);
        var fence = publication.getBean(PublicationFence.class);
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var publishing = CompletableFuture.runAsync(() -> work.run(() -> {
            store.lock(scope);
            held.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
        states(false);
        var blocking = CompletableFuture.runAsync(fence::pull);
        Thread.sleep(500);
        assertThat(blocking.isDone()).isFalse();
        release.countDown();
        publishing.get(5, TimeUnit.SECONDS);
        blocking.get(5, TimeUnit.SECONDS);
        assertThat(store.find(scope).orElseThrow().open()).isFalse();

        var jdbc = publication.getBean(JdbcClient.class);
        long started = System.nanoTime();
        assertThatThrownBy(() ->
                        work.run(() -> jdbc.sql("SELECT pg_sleep(10)").query().listOfRows()))
                .isInstanceOf(RuntimeException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));

        for (String backwards : new String[] {
            "UPDATE book_fence SET version = version - 1",
            "UPDATE book_fence SET state = 'OPEN'",
            "DELETE FROM book_fence"
        }) {
            assertThatThrownBy(() -> CatalogStack.asOwner(
                            "market_publication", backwards + " WHERE book_id = '" + stack.book + "'"))
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
