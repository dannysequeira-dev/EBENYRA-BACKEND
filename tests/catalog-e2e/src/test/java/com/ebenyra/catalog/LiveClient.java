package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/** The live gateway over a running view, and a real socket client of it. */
final class LiveClient implements AutoCloseable {

    static final String ORIGIN = "http://allowed.example";

    private final WebSocket socket;
    private final BlockingQueue<String> frames = new LinkedBlockingQueue<>();

    static ConfigurableApplicationContext gateway(String experienceUrl) {
        return com.ebenyra.websocketgateway.WebSocketGatewayApplication.builder()
                .run(
                        // The gateway has no database; the shared test classpath would give it one.
                        "--spring.autoconfigure.exclude="
                                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                                + "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration,"
                                + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
                                + "com.ebenyra.infrastructure.dataaccess.DataaccessAutoConfiguration,"
                                + "com.ebenyra.infrastructure.messaging.MessagingAutoConfiguration,"
                                + "com.ebenyra.infrastructure.outbox.InvalidationAutoConfiguration,"
                                + "com.ebenyra.infrastructure.outbox.OutboxAutoConfiguration",
                        "--server.port=0",
                        "--management.server.port=0",
                        "--ebenyra.transport.insecure-allowed=true",
                        "--EBENYRA_EXPERIENCE_URL=" + experienceUrl,
                        "--EBENYRA_REALTIME_TOKEN=" + ExperienceView.REALTIME,
                        "--EBENYRA_ALLOWED_ORIGINS=" + ORIGIN,
                        "--EBENYRA_REALTIME_POLL_DELAY=100ms");
    }

    /** A player of the book with a new session of the view, subscribed from the position. */
    LiveClient(
            ConfigurableApplicationContext gateway,
            ConfigurableApplicationContext experience,
            CatalogStack stack,
            String channel,
            String filter,
            String cursor)
            throws Exception {
        String scope = "{\"tenantId\":\"" + stack.tenant + "\",\"bookId\":\"" + stack.book + "\"}";
        var session = CatalogStack.post(experience, ExperienceView.PLAYER, "/v1/realtime/sessions", scope);
        assertThat(session.status()).isEqualTo(201);
        var listener = new WebSocket.Listener() {
            private final StringBuilder part = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                part.append(data);
                if (last) {
                    frames.add(part.toString());
                    part.setLength(0);
                }
                webSocket.request(1);
                return null;
            }
        };
        this.socket = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .header("Origin", ORIGIN)
                .subprotocols(
                        "ebenyra.realtime.v1",
                        "ticket." + session.body().get("ticket").asString())
                .buildAsync(
                        URI.create(CatalogStack.url(gateway).replaceFirst("^http", "ws") + "/v1/realtime"), listener)
                .get(5, TimeUnit.SECONDS);
        socket.sendText(
                        "{\"type\":\"SUBSCRIBE\",\"requestId\":\"r1\",\"channel\":\"" + channel + "\",\"scope\":"
                                + scope + ",\"filter\":" + filter + ",\"afterCursor\":\"" + cursor + "\"}",
                        true)
                .join();
    }

    JsonNode next() throws InterruptedException {
        String frame = frames.poll(30, TimeUnit.SECONDS);
        assertThat(frame).as("a frame within thirty seconds").isNotNull();
        return CatalogStack.JSON.readTree(frame);
    }

    /** The next frame of the type, passing over heartbeats and what else arrives before it. */
    JsonNode next(String type) throws InterruptedException {
        JsonNode frame = next();
        while (!type.equals(frame.path("type").asString())) {
            frame = next();
        }
        return frame;
    }

    @Override
    public void close() {
        socket.abort();
    }
}
