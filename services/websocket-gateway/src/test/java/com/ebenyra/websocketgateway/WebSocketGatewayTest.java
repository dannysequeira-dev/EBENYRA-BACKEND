package com.ebenyra.websocketgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** The running gateway with real WebSocket clients, in front of a stub of the view. */
class WebSocketGatewayTest {

    private static final String ORIGIN = "http://allowed.example";
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID BOOK = UUID.randomUUID();
    private static final String EVENT = UUID.randomUUID().toString();

    private static final String SPORT = UUID.randomUUID().toString();

    private static volatile boolean revoked;
    private static HttpServer stub;
    private static ConfigurableApplicationContext gateway;
    private static int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = String.valueOf(exchange.getRequestURI().getQuery());
            String asked = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status = 200;
            String answer;
            if (path.endsWith("redemptions")) {
                status = asked.contains("spent") ? 404 : 200;
                answer = "{\"sessionId\":\"" + UUID.randomUUID() + "\",\"tenantId\":\"" + TENANT
                        + "\",\"bookId\":\"" + BOOK + "\",\"expiresAt\":\""
                        + Instant.now().plusSeconds(120) + "\"}";
            } else if (revoked) {
                status = 404;
                answer = "{}";
            } else if (path.endsWith("/markets")) {
                answer = "{\"eventId\":\"" + EVENT + "\",\"boardRevision\":1,\"data\":[],\"nextCursor\":null,"
                        + "\"streamCursor\":\"c2\"}";
            } else if (query.contains("cursor=c1")) {
                answer = "{\"resnapshot\":false,\"cursor\":\"c2\",\"asOf\":\"now\",\"changes\":[{\"sequence\":2,"
                        + "\"eventId\":\"" + EVENT
                        + "\",\"event\":{\"sportingStatus\":\"IN_PROGRESS\",\"sport\":{\"id\":\"" + SPORT
                        + "\",\"name\":\"S\"}}}]}";
            } else {
                answer = "{\"resnapshot\":false,\"cursor\":\"c2\",\"asOf\":\"now\",\"changes\":[]}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        stub.start();
        gateway = WebSocketGatewayApplication.builder()
                .run(
                        "--server.port=0",
                        "--management.server.port=0",
                        "--ebenyra.transport.insecure-allowed=true",
                        "--EBENYRA_EXPERIENCE_URL=http://127.0.0.1:"
                                + stub.getAddress().getPort(),
                        "--EBENYRA_REALTIME_TOKEN=synthetic-realtime-token",
                        "--EBENYRA_ALLOWED_ORIGINS=" + ORIGIN,
                        "--EBENYRA_REALTIME_POLL_DELAY=100ms");
        port = Integer.parseInt(gateway.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll
    static void stop() {
        gateway.close();
        stub.stop(0);
    }

    private static final class Frames implements WebSocket.Listener {
        private final LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>();
        private final LinkedBlockingQueue<Integer> closed = new LinkedBlockingQueue<>();
        private final StringBuilder part = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            part.append(data);
            if (last) {
                received.add(part.toString());
                part.setLength(0);
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            closed.add(status);
            return null;
        }

        String next() throws InterruptedException {
            String frame = received.poll(5, TimeUnit.SECONDS);
            assertThat(frame).as("a frame within five seconds").isNotNull();
            PublishedProtocol.check(frame);
            return frame;
        }
    }

    private WebSocket connect(Frames frames, String origin, String ticket) {
        return client.newWebSocketBuilder()
                .header("Origin", origin)
                .connectTimeout(Duration.ofSeconds(5))
                .subprotocols("ebenyra.realtime.v1", "ticket." + ticket)
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/v1/realtime"), frames)
                .join();
    }

    private static String subscribe(UUID book, String channel, String filter) {
        return "{\"type\":\"SUBSCRIBE\",\"requestId\":\"r1\",\"channel\":\"" + channel
                + "\",\"scope\":{\"tenantId\":\"" + TENANT + "\",\"bookId\":\"" + book
                + "\"},\"filter\":" + filter + ",\"afterCursor\":\"c1\"}";
    }

    @Test
    void aClientIsToldOfItsOwnBookOnlyAndIsCutOffWhenItsSessionEnds() throws Exception {
        revoked = false;
        var frames = new Frames();
        WebSocket socket = connect(frames, ORIGIN, "a".repeat(43));
        assertThat(socket.getSubprotocol()).isEqualTo("ebenyra.realtime.v1");

        socket.sendText(subscribe(UUID.randomUUID(), "sports.navigation", "{}"), true)
                .join();
        assertThat(frames.next()).contains("\"ERROR\"", "FORBIDDEN");

        socket.sendText(subscribe(BOOK, "events.board", "{\"view\":\"UPCOMING\"}"), true)
                .join();
        assertThat(frames.next()).contains("SUBSCRIBED");
        // The event is live, so for a board of upcoming events it is gone.
        assertThat(frames.next())
                .contains("\"DELTA\"", "\"previousCursor\":\"c1\"", "\"cursor\":\"c2\"", EVENT, "\"event\":null");

        revoked = true;
        assertThat(frames.closed.poll(5, TimeUnit.SECONDS)).isEqualTo(4401);
    }

    @Test
    void aWatchOfAnEventIsSentItsMarketsInAPublishedFrame() throws Exception {
        revoked = false;
        var frames = new Frames();
        WebSocket socket = connect(frames, ORIGIN, "d".repeat(43));

        socket.sendText(subscribe(BOOK, "event.markets", "{\"eventId\":\"" + EVENT + "\"}"), true)
                .join();

        assertThat(frames.next()).contains("SUBSCRIBED");
        assertThat(frames.next()).contains("\"markets\":{", "\"boardRevision\":1");
        socket.abort();
    }

    @Test
    void noConnectionWithoutAnAllowedOriginAndAGoodTicketAndNothingElseIsServed() throws Exception {
        assertThatThrownBy(() -> connect(new Frames(), "http://other.example", "a".repeat(43)))
                .isInstanceOf(CompletionException.class);
        assertThatThrownBy(() -> connect(new Frames(), ORIGIN, "spent-" + "a".repeat(40)))
                .isInstanceOf(CompletionException.class);
        for (String path : new String[] {"/internal/v1/stream", "/v1/realtime/", "/v1/%72ealtime"}) {
            var response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).as(path).isEqualTo(401);
        }
    }

    @Test
    void aFloodingClientIsCutOff() throws Exception {
        revoked = false;
        var frames = new Frames();
        WebSocket socket = connect(frames, ORIGIN, "b".repeat(43));
        for (int i = 0; i < 30 && !socket.isOutputClosed(); i++) {
            socket.sendText("{\"type\":\"NOISE\"}", true).join();
        }
        assertThat(frames.closed.poll(5, TimeUnit.SECONDS)).isEqualTo(4400);
    }

    @Test
    void aSportFilterKeepsWhatMatchesAndADamagedFilterIsRefused() throws Exception {
        revoked = false;
        var frames = new Frames();
        WebSocket socket = connect(frames, ORIGIN, "c".repeat(43));

        for (String damaged : new String[] {"{\"sportId\":7}", "{\"sportID\":\"x\"}", "7"}) {
            socket.sendText(subscribe(BOOK, "events.board", damaged), true).join();
            assertThat(frames.next()).contains("INVALID_REQUEST");
        }
        socket.sendText(subscribe(BOOK, "events.board", "{\"sportId\":7}"), true)
                .join();
        assertThat(frames.next()).contains("\"ERROR\"", "INVALID_REQUEST");

        socket.sendText(
                        subscribe(BOOK, "events.board", "{\"sportId\":\"" + SPORT.toUpperCase(Locale.ROOT) + "\"}"),
                        true)
                .join();
        assertThat(frames.next()).contains("SUBSCRIBED");
        assertThat(frames.next()).contains(EVENT, "\"sportingStatus\":\"IN_PROGRESS\"");
        socket.abort();
    }
}
