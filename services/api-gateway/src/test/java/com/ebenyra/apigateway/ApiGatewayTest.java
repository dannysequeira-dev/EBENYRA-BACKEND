package com.ebenyra.apigateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** The running gateway in front of a stub that records what reaches it. */
class ApiGatewayTest {

    private static final String PLAYER = "synthetic-player-token";
    private static final String STAFF = "synthetic-staff-token";
    private static final UUID TENANT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOOK = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private record Received(String method, String uri, Headers headers, String body) {}

    private static final List<Received> RECEIVED = new ArrayList<>();
    private static HttpServer stub;
    private static ConfigurableApplicationContext gateway;
    private static URI base;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.setExecutor(Executors.newCachedThreadPool());
        stub.createContext("/", exchange -> {
            // Sends the headers and part of the answer, and then nothing.
            if (exchange.getRequestURI().getPath().endsWith("main-lines")) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                return;
            }
            synchronized (RECEIVED) {
                RECEIVED.add(new Received(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders(),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            }
            boolean refused = exchange.getRequestURI().getPath().endsWith("history");
            byte[] answer = "{\"from\":\"stub\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Set-Cookie", "upstream=1");
            exchange.sendResponseHeaders(refused ? 403 : 200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        stub.start();
        String address = "http://127.0.0.1:" + stub.getAddress().getPort();
        String scope = TENANT + "/" + BOOK;
        gateway = ApiGatewayApplication.builder()
                .run(
                        "--server.port=0",
                        "--management.server.port=0",
                        "--ebenyra.transport.insecure-allowed=true",
                        "--EBENYRA_CALLER_PLAYER_SHA256=" + sha256(PLAYER),
                        "--EBENYRA_CALLER_PLAYER_SCOPES=" + scope,
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha256(STAFF),
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scope,
                        "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SHA256=" + sha256("synthetic-partner-token"),
                        "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SCOPES=" + scope,
                        "--EBENYRA_EXPERIENCE_URL=" + address,
                        "--EBENYRA_TRADING_URL=" + address,
                        "--EBENYRA_PUBLICATION_URL=" + address,
                        "--EBENYRA_GATEWAY_DEADLINE=2s",
                        // Nothing listens here.
                        "--EBENYRA_FEED_URL=http://127.0.0.1:1");
        base = URI.create("http://127.0.0.1:" + gateway.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll
    static void stop() {
        gateway.close();
        stub.stop(0);
    }

    @BeforeEach
    void forget() {
        synchronized (RECEIVED) {
            RECEIVED.clear();
        }
    }

    private static String sha256(String token) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private HttpResponse<String> send(String method, String path, String token, String body, String... headers) {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aListedRequestReachesItsServiceWithTheCallersTokenAndNoOtherHeaderOfTheCaller() {
        String query = "tenantId=" + TENANT + "&bookId=" + BOOK;

        var response = send(
                "GET",
                "/player/v1/events?" + query,
                PLAYER,
                null,
                "X-Tenant-Id",
                "someone-else",
                "X-Caller",
                "operations",
                "Cookie",
                "session=1",
                "X-Forwarded-For",
                "10.0.0.1");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("stub");
        assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
        assertThat(RECEIVED).singleElement().satisfies(received -> {
            assertThat(received.uri()).isEqualTo("/v1/events?" + query);
            assertThat(received.headers().get("Authorization")).containsExactly("Bearer " + PLAYER);
            // Everything that reaches the service, so that a header added by mistake fails here.
            assertThat(received.headers().keySet().stream().map(name -> name.toLowerCase(Locale.ROOT)))
                    .isSubsetOf(
                            "authorization", "x-correlation-id", "host", "user-agent", "content-length", "connection");
        });
    }

    @Test
    void thePriceOfOneMarketIsForPlayersOnly() {
        UUID market = UUID.randomUUID();
        String path = "/player/v1/markets/" + market + "/prices?tenantId=" + TENANT + "&bookId=" + BOOK;

        assertThat(send("GET", path, STAFF, null).statusCode()).isEqualTo(403);
        assertThat(send("GET", path, PLAYER, null).statusCode()).isEqualTo(200);

        assertThat(RECEIVED)
                .singleElement()
                .satisfies(received -> assertThat(received.uri())
                        .isEqualTo("/v1/markets/" + market + "/prices?tenantId=" + TENANT + "&bookId=" + BOOK));
    }

    @Test
    void aWriteKeepsItsBodyAndTheRefusalOfTheServiceComesBack() {
        UUID event = UUID.randomUUID();

        assertThat(send("POST", "/staff/v1/board/events/" + event, STAFF, "{\"a\":1}")
                        .statusCode())
                .isEqualTo(200);
        assertThat(send("GET", "/staff/v1/trading/history", STAFF, null).statusCode())
                .isEqualTo(403);

        assertThat(RECEIVED.getFirst().uri()).isEqualTo("/internal/v1/board/events/" + event);
        assertThat(RECEIVED.getFirst().body()).isEqualTo("{\"a\":1}");
    }

    @Test
    void nothingPassesWithoutAKnownTokenTheAudienceAndAScopeOfTheCaller() {
        assertThat(send("GET", "/player/v1/events", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/player/v1/events", "synthetic-unknown", null).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/staff/v1/trading/history", PLAYER, null).statusCode())
                .isEqualTo(403);
        assertThat(send("GET", "/player/v1/events", STAFF, null).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/player/v1/events?tenantId=" + TENANT + "&bookId=" + UUID.randomUUID(), PLAYER, null)
                        .statusCode())
                .isEqualTo(403);
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void whatIsNotListedDoesNotExist() {
        for (String path : List.of(
                "/internal/v1/trading/history",
                "/player/v1/stream",
                "/staff/v1/publications",
                "/player/v1/events/not-an-identifier",
                "/player/v1/events/%2e%2e",
                "/player/v1/events;x=1")) {
            assertThat(send("GET", path, PLAYER, null).statusCode()).as(path).isIn(400, 403, 404);
        }
        assertThat(send("POST", "/player/v1/events", PLAYER, "{}").statusCode()).isEqualTo(404);
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void anOversizedOrUntypedBodyIsRefusedAndAServiceThatDoesNotAnswerIsUnavailable() {
        String path = "/staff/v1/trading/instructions";

        assertThat(send("POST", path, STAFF, "x".repeat(262_145)).statusCode()).isEqualTo(400);
        assertThat(send("POST", path, STAFF, null).statusCode()).isEqualTo(400);
        assertThat(send("GET", "/partner/v1/odds/streams/main", "synthetic-partner-token", null)
                        .statusCode())
                .isEqualTo(503);
        assertThat(RECEIVED).isEmpty();
    }

    @Test
    void anAnswerThatStallsAfterItsHeadersEndsAtTheDeadline() {
        long start = System.nanoTime();

        assertThat(send("GET", "/staff/v1/trading/main-lines", STAFF, null).statusCode())
                .isEqualTo(503);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
        assertThat(send("GET", "/staff/v1/trading/suspensions", STAFF, null).statusCode())
                .isEqualTo(200);
    }
}
