package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.CatalogStack.sha;
import static com.ebenyra.catalog.MarketFixtures.TEMPLATES;
import static com.ebenyra.catalog.MarketFixtures.TYPES;
import static com.ebenyra.catalog.MarketFixtures.binding;
import static com.ebenyra.catalog.MarketFixtures.outcome;
import static com.ebenyra.catalog.MarketFixtures.specifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.sportsfeedadapter.SportsFeedAdapterApplication;
import com.ebenyra.sportsfeedadapter.adapter.out.provider.WebSocketProviderStream;
import com.ebenyra.sportsfeedadapter.application.FeedService;
import com.ebenyra.sportsfeedadapter.application.PullService;
import com.sun.net.httpserver.HttpServer;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** S08 with its real market owner, a pushing partner and a pulled synthetic provider on the local host. */
class SportsFeedAdapterIT {

    private static final String READER = "synthetic-feed-adapter-token";
    private static final String PARTNER = "synthetic-provider-a-token";
    private static final String PROVIDER = "synthetic-reference-a";

    private static final String WITHOUT_ORM = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
            + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration";

    private static CatalogStack stack;
    private static ConfigurableApplicationContext feed;
    private static HttpServer provider;
    private static UUID market;

    /** What the synthetic provider sends next, and the cursors it was asked to resume from. */
    private static final List<String> OFFERED = new CopyOnWriteArrayList<>();

    private static final List<String> RESUMED = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void start() throws IOException {
        stack = new CatalogStack();
        market = market();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/stream", exchange -> {
            String after = exchange.getRequestHeaders().getFirst("Last-Event-ID");
            RESUMED.add(after == null ? "" : after);
            StringBuilder events = new StringBuilder();
            OFFERED.forEach(data -> events.append("data: ").append(data).append("\n\n"));
            byte[] body = events.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            // Like a real event stream, the response stays open after the events.
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
                out.flush();
                Thread.sleep(4000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException closedByTheReader) {
                exchange.close();
            }
        });
        provider.start();
        String scopes = stack.tenant + "/" + stack.book;
        feed = SportsFeedAdapterApplication.builder()
                .run(CatalogStack.arguments(
                        "sports_feed_adapter",
                        WITHOUT_ORM,
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-feed-token"),
                        "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SHA256=" + sha(PARTNER),
                        "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SCOPES=" + scopes,
                        "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                        "--EBENYRA_MARKETS_TOKEN=" + READER,
                        "--ebenyra.feed.pull.enabled=true",
                        "--ebenyra.feed.pull.delay=200ms",
                        "--ebenyra.feed.pull.url=http://127.0.0.1:"
                                + provider.getAddress().getPort() + "/stream",
                        "--ebenyra.feed.pull.token=synthetic-pull-token",
                        "--ebenyra.feed.pull.provider-id=" + PROVIDER,
                        "--ebenyra.feed.pull.stream-id=pulled",
                        "--ebenyra.feed.pull.tenant-id=" + stack.tenant,
                        "--ebenyra.feed.pull.book-id=" + stack.book));
        map("pushed");
        map("pulled");
        map("socket");
        map("partial");
        map("refused");
    }

    @AfterAll
    static void stop() throws IOException {
        try {
            FactContract.published().check("sports-feed-adapter");
        } finally {
            feed.close();
            provider.stop(0);
            stack.close();
        }
    }

    private static UUID market() {
        var markets = new MarketFixtures(stack);
        var events = new EventFixtures(stack);
        String code = "F" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        UUID sport = events.sport(code);
        var game = markets.game(events, sport, code);
        UUID type = markets.active(TYPES, code, MarketFixtures.total());
        UUID template =
                markets.active(TEMPLATES, code, binding(type, sport, List.of("REGULATION"), List.of(), List.of()));
        return UUID.fromString(ok(markets.market(markets.marketBody(
                        game.event(),
                        template,
                        "REGULATION",
                        List.of(specifier("line", "2.5")),
                        List.of(outcome("OVER"), outcome("UNDER")),
                        true)))
                .body()
                .get("id")
                .asString());
    }

    private static void map(String stream) {
        map(stream, "total-25");
    }

    private static void map(String stream, String externalMarket) {
        int revision = ok(get(stack.markets, OPERATIONS, "/internal/v1/markets/" + market + stack.scopeQuery()))
                .body()
                .get("revision")
                .asInt();
        Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("providerId", PROVIDER);
        mapping.put("streamId", stream);
        mapping.put("externalEventId", "fixture-001");
        mapping.put("externalMarketId", externalMarket);
        mapping.put("version", 1);
        mapping.put("marketId", market);
        mapping.put("marketRevision", revision);
        mapping.put("eventId", UUID.randomUUID());
        mapping.put("eventRevision", 0);
        mapping.put("selections", Map.of("over", "OUTCOME:OVER", "under", "OUTCOME:UNDER"));
        Map<String, Object> body =
                Map.of("tenantId", stack.tenant, "bookId", stack.book, "reason", "synthetic", "mapping", mapping);
        ok(post(feed, OPERATIONS, "/internal/v1/feed/mappings", body));
    }

    @Test
    void aRetiredMappingTakesNothingMoreAndNoSnapshotNeedsItsMarket() {
        map("retired");
        map("retired", "total-kept");
        ok(push(proposal("retired", 1, "-115")));
        assertThat(currentOf("retired")).containsExactly("1");
        var health = ok(get(feed, PARTNER, "/v1/partner/odds/streams/retired" + stack.scopeQuery()))
                .body();
        assertThat(health.get("idle").asBoolean()).isFalse();
        assertThat(health.get("lastAcceptedAt").isNull()).isFalse();

        Map<String, Object> retirement = new LinkedHashMap<>();
        retirement.put("providerId", PROVIDER);
        retirement.put("streamId", "retired");
        retirement.put("externalEventId", "fixture-001");
        retirement.put("externalMarketId", "total-25");
        retirement.put("version", 2);
        retirement.put("retired", true);
        // The revisions are required fields of the body and are not read for a retirement.
        retirement.put("marketRevision", 0);
        retirement.put("eventRevision", 0);
        retirement.put("selections", Map.of());
        ok(post(
                feed,
                OPERATIONS,
                "/internal/v1/feed/mappings",
                Map.of("tenantId", stack.tenant, "bookId", stack.book, "reason", "dropped", "mapping", retirement)));

        assertThat(currentOf("retired")).isEmpty();
        assertThat(push(proposal("retired", 2, "-110")).code()).isEqualTo("UNMAPPED_MARKET");
        // A snapshot states the market that is still mapped, and is complete without the retired one.
        var kept = proposal("retired", 3, "-120");
        kept.put("externalMarketId", "total-kept");
        assertThat(ok(snapshot(3, kept)).body()).hasSize(1);
    }

    @Test
    void thePublishedSampleIsAcceptedAsWrittenAndItsFieldsAreTheContracts() throws IOException {
        map("sample");
        var contracts = java.nio.file.Path.of("../../contracts/feed");
        var sample = (tools.jackson.databind.node.ObjectNode) CatalogStack.JSON.readTree(
                java.nio.file.Files.readString(contracts.resolve("odds-proposal.sample.json")));
        var schema = CatalogStack.JSON
                .readTree(java.nio.file.Files.readString(contracts.resolve("partner-odds.v1.openapi.json")))
                .path("components")
                .path("schemas")
                .path("Proposal");
        assertThat(schema.path("properties").propertyNames()).containsAll(sample.propertyNames());
        schema.path("required")
                .forEach(name -> assertThat(sample.has(name.asString()))
                        .as(name.asString())
                        .isTrue());
        // Only what is of this run is put in: the scope and a life that has not passed.
        sample.put("tenantId", stack.tenant.toString());
        sample.put("bookId", stack.book.toString());
        sample.put("observedAt", Instant.now().toString());
        sample.put("expiresAt", Instant.now().plusSeconds(45).toString());

        assertThat(ok(push(sample)).body().get("kind").asString()).isEqualTo("ACCEPTED_FOR_PROCESSING");
    }

    private static Map<String, Object> proposal(String stream, long sequence, String over) {
        Instant now = Instant.now();
        Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("schemaVersion", 1);
        proposal.put("providerId", PROVIDER);
        proposal.put("tenantId", stack.tenant);
        proposal.put("bookId", stack.book);
        proposal.put("streamId", stream);
        proposal.put("messageId", "quote-" + sequence);
        proposal.put("sequence", sequence);
        proposal.put("cursor", Long.toString(sequence));
        proposal.put("observedAt", now.toString());
        proposal.put("expiresAt", now.plusSeconds(45).toString());
        proposal.put("externalEventId", "fixture-001");
        proposal.put("externalMarketId", "total-25");
        proposal.put("oddsFormat", "AMERICAN");
        proposal.put(
                "selections",
                List.of(
                        Map.of("externalSelectionId", "over", "odds", over),
                        Map.of("externalSelectionId", "under", "odds", "-105")));
        proposal.put("reason", "synthetic");
        return proposal;
    }

    private static CatalogStack.Response push(Object message) {
        return post(feed, PARTNER, "/v1/partner/odds/proposals", message);
    }

    private static CatalogStack.Response snapshot(long watermark, Object... messages) {
        return post(
                feed,
                PARTNER,
                "/v1/partner/odds/snapshots",
                Map.of(
                        "tenantId",
                        stack.tenant,
                        "bookId",
                        stack.book,
                        "watermark",
                        watermark,
                        "proposals",
                        List.of(messages)));
    }

    private static List<String> currentOf(String stream) {
        var current = ok(get(
                        feed, OPERATIONS, "/internal/v1/feed/markets/" + market + "/proposals" + stack.scopeQuery()))
                .body()
                .get("proposals");
        List<String> sequences = new ArrayList<>();
        current.forEach(receipt -> {
            var message = receipt.get("proposal");
            if (stream.equals(message.get("streamId").asString())) {
                sequences.add(message.get("sequence").asString());
            }
        });
        return sequences;
    }

    private static boolean gap(String stream) {
        return ok(get(feed, PARTNER, "/v1/partner/odds/streams/" + stream + stack.scopeQuery()))
                .body()
                .get("gap")
                .asBoolean();
    }

    private static long accepted(String stream) {
        return CatalogStack.count(
                "sports_feed_adapter",
                "SELECT count(*) FROM feed_receipt WHERE tenant_id = ? AND stream_id = ?",
                stack.tenant,
                stream);
    }

    @Test
    void aPushedStreamAnswersDuplicatesRefusesConflictsAndStopsAtAGapUntilASnapshot() {
        var first = proposal("pushed", 100, "-115");
        var accepted = ok(push(first)).body();
        assertThat(accepted.get("kind").asString()).isEqualTo("ACCEPTED_FOR_PROCESSING");
        var repeated = ok(push(first)).body();
        assertThat(repeated.get("kind").asString()).isEqualTo("DUPLICATE");
        assertThat(repeated.get("receipt")).isEqualTo(accepted.get("receipt"));
        var altered = new LinkedHashMap<>(first);
        altered.put("reason", "changed");
        assertThat(push(altered).code()).isEqualTo("IDENTITY_CONFLICT");
        assertThat(push(proposal("pushed", 99, "-110")).code()).isEqualTo("STALE_SEQUENCE");

        assertThat(currentOf("pushed")).containsExactly("100");
        assertThat(push(proposal("pushed", 103, "-110")).code()).isEqualTo("SEQUENCE_GAP");
        assertThat(gap("pushed")).isTrue();
        assertThat(currentOf("pushed")).isEmpty();
        ok(push(proposal("pushed", 101, "-112")));
        assertThat(gap("pushed")).isTrue();
        assertThat(currentOf("pushed")).isEmpty();

        var full = proposal("pushed", 110, "-120");
        assertThat(ok(snapshot(110, full)).body()).hasSize(1);
        assertThat(ok(snapshot(110, full)).body().get(0).get("kind").asString()).isEqualTo("DUPLICATE");
        assertThat(gap("pushed")).isFalse();
        var last = proposal("pushed", 111, "-118");
        last.put("expiresAt", Instant.now().plusSeconds(3).toString());
        ok(push(last));
        assertThat(currentOf("pushed")).containsExactly("111");
        assertThat(CatalogStack.count(
                        "sports_feed_adapter",
                        "SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND aggregate_type = 'FeedStream'",
                        stack.tenant))
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    void aShortLivedNewerPriceNeverBringsBackTheOlderOne() throws InterruptedException {
        ok(push(proposal("partial", 1, "-115")));
        var newer = proposal("partial", 2, "-200");
        newer.put("expiresAt", Instant.now().plusSeconds(2).toString());
        ok(push(newer));
        Thread.sleep(2500);
        assertThat(currentOf("partial")).isEmpty();
    }

    @Test
    void refusalsAreKeptAndLeaveTheStreamUnhealthy() {
        ok(push(proposal("refused", 1, "-115")));
        var partial = proposal("refused", 2, "-115");
        partial.put("selections", List.of(Map.of("externalSelectionId", "over", "odds", "-115")));
        assertThat(push(partial).code()).isEqualTo("INCOMPLETE_PROPOSAL");
        assertThat(gap("refused")).isTrue();
        assertThat(currentOf("refused")).isEmpty();
        var expired = proposal("refused", 2, "-115");
        expired.put("messageId", "late");
        expired.put("observedAt", Instant.now().minusSeconds(30).toString());
        expired.put("expiresAt", Instant.now().minusSeconds(1).toString());
        assertThat(push(expired).code()).isEqualTo("EXPIRED_PROPOSAL");
        var fraction = proposal("refused", 2, "-115");
        fraction.put("sequence", 2.5);
        assertThat(push(fraction).status()).isEqualTo(400);
        assertThat(accepted("refused")).isEqualTo(1);
        assertThat(CatalogStack.count(
                        "sports_feed_adapter",
                        "SELECT count(*) FROM feed_refusal WHERE tenant_id = ? AND stream_id = 'refused'",
                        stack.tenant))
                .isEqualTo(2);
    }

    @Test
    void anotherIdentityBookCredentialOrAnOversizedBodyIsRefused() {
        var other = proposal("pushed", 500, "-115");
        other.put("providerId", "someone-else");
        assertThat(push(other).status()).isEqualTo(403);
        var elsewhere = proposal("pushed", 500, "-115");
        elsewhere.put("bookId", UUID.randomUUID());
        assertThat(push(elsewhere).status()).isEqualTo(403);
        assertThat(post(feed, OPERATIONS, "/v1/partner/odds/proposals", proposal("pushed", 500, "-115"))
                        .status())
                .isEqualTo(403);
        assertThat(post(feed, "wrong-token", "/v1/partner/odds/proposals", proposal("pushed", 500, "-115"))
                        .status())
                .isEqualTo(401);
        assertThat(push(proposal("never-mapped", 1, "-115")).code()).isEqualTo("UNMAPPED_MARKET");
        assertThat(CatalogStack.count(
                        "sports_feed_adapter",
                        "SELECT count(*) FROM feed_stream WHERE tenant_id = ? AND stream_id = 'never-mapped'",
                        stack.tenant))
                .isZero();
        var huge = proposal("pushed", 500, "-115");
        huge.put("reason", "x".repeat(300_000));
        assertThat(push(huge).status()).isEqualTo(413);
    }

    @Test
    void thePulledStreamIsAcceptedOnceAndResumesFromItsCursor() throws InterruptedException {
        OFFERED.add(CatalogStack.JSON.writeValueAsString(proposal("pulled", 1, "-115")));
        OFFERED.add(CatalogStack.JSON.writeValueAsString(proposal("pulled", 2, "-112")));
        // Two reads after the cursor appears: the replayed messages were processed again.
        for (int attempt = 0; attempt < 300 && resumes("2") < 2; attempt++) {
            Thread.sleep(100);
        }
        assertThat(resumes("2")).isGreaterThanOrEqualTo(2);
        assertThat(accepted("pulled")).isEqualTo(2);
        assertThat(gap("pulled")).isFalse();
    }

    @Test
    void aWebSocketStreamTakesTheSamePathAndResumesFromItsCursor() throws Exception {
        List<String> subscriptions = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<String> offered = List.of(
                CatalogStack.JSON.writeValueAsString(proposal("socket", 1, "-115")),
                CatalogStack.JSON.writeValueAsString(proposal("socket", 2, "-112")));
        try (var server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> serve(server, offered, subscriptions));
            var pull = new PullService(
                    feed.getBean(FeedService.class),
                    new WebSocketProviderStream(
                            URI.create("http://127.0.0.1:" + server.getLocalPort() + "/socket"),
                            "synthetic-pull-token",
                            CatalogStack.JSON,
                            feed.getBean(TransportPolicy.class),
                            Duration.ofSeconds(1)));
            var scope = new Scope(stack.tenant, stack.book);

            assertThat(pull.pull(scope, PROVIDER, "socket").submitted()).isEqualTo(2);
            // Replayed by the provider: processed again and accepted once.
            assertThat(pull.pull(scope, PROVIDER, "socket").submitted()).isEqualTo(2);
        }
        assertThat(subscriptions).hasSize(2);
        assertThat(subscriptions.getFirst()).contains("\"after\":\"\"");
        assertThat(subscriptions.getLast()).contains("\"after\":\"2\"");
        assertThat(accepted("socket")).isEqualTo(2);
        assertThat(gap("socket")).isFalse();
    }

    @Test
    void aBacklogOverTheSizeLimitStillMovesOnAndAnEmptyMessageIsNoContract() throws Exception {
        List<String> backlog = new java.util.ArrayList<>();
        backlog.add(CatalogStack.JSON.writeValueAsString(proposal("backlog", 1, "-115")));
        for (int i = 0; i < 6; i++) {
            backlog.add("\"" + "x".repeat(60_000) + "\"");
        }
        map("backlog");
        assertThat(pullSocket(backlog, "backlog")).isEqualTo(1);
        assertThatThrownBy(() -> pullSocket(List.of("null"), "backlog")).hasMessageContaining("no contract");
    }

    private static int pullSocket(List<String> offered, String stream) throws IOException {
        try (var server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> serve(server, offered, new java.util.concurrent.CopyOnWriteArrayList<>()));
            var source = new WebSocketProviderStream(
                    URI.create("http://127.0.0.1:" + server.getLocalPort() + "/socket"),
                    "synthetic-pull-token",
                    CatalogStack.JSON,
                    feed.getBean(TransportPolicy.class),
                    Duration.ofSeconds(1));
            return new PullService(feed.getBean(FeedService.class), source)
                    .pull(new Scope(stack.tenant, stack.book), PROVIDER, stream)
                    .submitted();
        }
    }

    /** A small WebSocket endpoint: it checks the credential, reads one subscription and sends the offered messages. */
    private static void serve(ServerSocket server, List<String> offered, List<String> subscriptions) {
        while (!server.isClosed()) {
            try (var socket = server.accept()) {
                var in = new DataInputStream(socket.getInputStream());
                var out = socket.getOutputStream();
                Map<String, String> headers = new java.util.HashMap<>();
                for (String line = line(in); !line.isEmpty(); line = line(in)) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        headers.put(
                                line.substring(0, colon).toLowerCase(java.util.Locale.ROOT),
                                line.substring(colon + 1).strip());
                    }
                }
                if (!"Bearer synthetic-pull-token".equals(headers.get("authorization"))) {
                    continue;
                }
                String accept = Base64.getEncoder()
                        .encodeToString(MessageDigest.getInstance("SHA-1")
                                .digest((headers.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                                        .getBytes(StandardCharsets.US_ASCII)));
                out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                in.readUnsignedByte();
                int length = in.readUnsignedByte() & 0x7f;
                byte[] mask = in.readNBytes(4);
                byte[] payload = in.readNBytes(length);
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i % 4];
                }
                subscriptions.add(new String(payload, StandardCharsets.UTF_8));
                for (String message : offered) {
                    byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
                    // The protocol wants the shortest form of a length.
                    out.write(
                            bytes.length < 126
                                    ? new byte[] {(byte) 0x81, (byte) bytes.length}
                                    : new byte[] {(byte) 0x81, 126, (byte) (bytes.length >> 8), (byte) bytes.length});
                    out.write(bytes);
                }
                out.write(new byte[] {(byte) 0x88, 0});
                out.flush();
                // Until the reader ends the connection.
                while (in.read() >= 0) {
                    Thread.onSpinWait();
                }
            } catch (IOException closed) {
                // The next connection, if the test still runs.
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private static String line(DataInputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int read = in.read(); read >= 0 && read != '\n'; read = in.read()) {
            if (read != '\r') {
                line.append((char) read);
            }
        }
        return line.toString();
    }

    @Test
    void aProposalWhoseFactCannotBeWrittenIsNotAccepted() {
        map("rollback");
        var quote = proposal("rollback", 1, "-115");
        CatalogStack.asOwner("sports_feed_adapter", "REVOKE INSERT ON outbox_event FROM sports_feed_adapter_app");
        try {
            assertThat(push(quote).status()).isGreaterThanOrEqualTo(500);
        } finally {
            CatalogStack.asOwner("sports_feed_adapter", "GRANT INSERT ON outbox_event TO sports_feed_adapter_app");
        }
        assertThat(accepted("rollback")).isZero();

        ok(push(quote));
        assertThat(accepted("rollback")).isOne();
    }

    private static long resumes(String cursor) {
        return RESUMED.stream().filter(cursor::equals).count();
    }
}
