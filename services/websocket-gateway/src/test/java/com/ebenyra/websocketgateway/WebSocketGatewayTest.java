package com.ebenyra.websocketgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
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

    /** The session of a client that takes nothing; its view changes on every read and is large. */
    private static final String SLOW_SESSION = UUID.randomUUID().toString();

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
                String session = asked.contains("slow-")
                        ? SLOW_SESSION
                        : UUID.randomUUID().toString();
                answer = "{\"sessionId\":\"" + session + "\",\"tenantId\":\"" + TENANT
                        + "\",\"bookId\":\"" + BOOK + "\",\"expiresAt\":\""
                        + Instant.now().plusSeconds(120) + "\"}";
            } else if (revoked) {
                status = 404;
                answer = "{}";
            } else if (path.endsWith("/markets") && query.contains(SLOW_SESSION)) {
                answer = "{\"eventId\":\"" + EVENT + "\",\"data\":\"" + "x".repeat(400_000) + "\"}";
            } else if (query.contains(SLOW_SESSION)) {
                long next = Long.parseLong(query.replaceAll(".*cursor=c(\\d+).*", "$1")) + 1;
                answer = "{\"resnapshot\":false,\"cursor\":\"c" + next
                        + "\",\"asOf\":\"now\",\"changes\":[{\"sequence\":" + next + ",\"eventId\":\"" + EVENT
                        + "\",\"event\":{}}]}";
            } else if (path.endsWith("/markets")) {
                answer = "{\"eventId\":\"" + EVENT + "\",\"boardRevision\":1,\"data\":[],\"nextCursor\":null,"
                        + "\"streamCursor\":\"c2\",\"asOf\":\"2026-01-01T00:00:00Z\",\"freshness\":\"CURRENT\"}";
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

    /** Opens a socket by hand, so that nothing on this side ever takes what the gateway sends. */
    private static Socket deaf() throws IOException {
        var socket = new Socket();
        socket.setReceiveBufferSize(4096);
        socket.setSoTimeout(5_000);
        socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
        // Any sixteen bytes: the protocol only asks to have them answered.
        String nonce = Base64.getEncoder().encodeToString("sixteen bytes ok".getBytes(StandardCharsets.US_ASCII));
        String handshake = "GET /v1/realtime HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + nonce
                + "\r\nSec-WebSocket-Version: 13\r\nOrigin: " + ORIGIN
                + "\r\nSec-WebSocket-Protocol: ebenyra.realtime.v1, ticket.slow-" + "a".repeat(38) + "\r\n\r\n";
        socket.getOutputStream().write(handshake.getBytes(StandardCharsets.US_ASCII));
        byte[] text = subscribe(BOOK, "event.markets", "{\"eventId\":\"" + EVENT + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        var frame = new ByteArrayOutputStream();
        // A final text frame, masked with a zero key, of a length that takes two bytes.
        frame.write(0x81);
        frame.write(0x80 | 126);
        frame.write(text.length >> 8);
        frame.write(text.length & 0xff);
        frame.write(new byte[4]);
        frame.write(text);
        socket.getOutputStream().write(frame.toByteArray());
        return socket;
    }

    @Test
    void aClientThatTakesNothingIsEndedAndHoldsUpNoOtherClient() throws Exception {
        revoked = false;
        try (var slow = deaf()) {
            // The connection is left unread while the gateway fills it and then waits on it.
            var frames = new Frames();
            for (int i = 0; i < 3; i++) {
                Thread.sleep(2_000);
                WebSocket healthy = connect(frames, ORIGIN, "e".repeat(43));
                healthy.sendText(subscribe(BOOK, "events.board", "{\"view\":\"ALL\"}"), true)
                        .join();
                assertThat(frames.next()).contains("SUBSCRIBED");
                assertThat(frames.next()).contains("\"DELTA\"");
                healthy.abort();
            }
            // Past the longest the gateway waits on one write.
            Thread.sleep(40_000);

            Instant end = Instant.now().plusSeconds(60);
            byte[] taken = new byte[65_536];
            boolean ended = false;
            try {
                while (!ended && Instant.now().isBefore(end)) {
                    ended = slow.getInputStream().read(taken) < 0;
                }
            } catch (SocketTimeoutException silent) {
                // Still open and only quiet: not ended.
                ended = false;
            } catch (SocketException reset) {
                ended = true;
            }
            assertThat(ended).as("the gateway ended the connection").isTrue();
        }
    }
}
