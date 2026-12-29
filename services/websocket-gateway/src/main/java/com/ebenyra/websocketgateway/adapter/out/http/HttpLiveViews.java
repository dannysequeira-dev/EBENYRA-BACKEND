package com.ebenyra.websocketgateway.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.websocketgateway.application.port.LiveViews;
import com.ebenyra.websocketgateway.domain.Change;
import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.TickerEntry;
import com.ebenyra.websocketgateway.domain.TickerPage;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** S35 over HTTP with the gateway's own credential, which there reads only on behalf of a session. */
public final class HttpLiveViews implements LiveViews {

    private static final int MAX_REPLY = 1_048_576;

    private final URI base;
    private final String token;
    private final Duration deadline;
    private final JsonMapper json;
    private final HttpClient client;

    public HttpLiveViews(URI base, String token, Duration deadline, JsonMapper json, TransportPolicy transport) {
        transport.requireSecureTarget(base);
        this.base = base;
        this.token = token;
        this.deadline = deadline;
        this.json = json;
        this.client = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
    }

    @Override
    public Optional<LiveSession> redeem(String ticket) {
        var request = request("/internal/v1/realtime/redemptions")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        json.writeValueAsString(json.createObjectNode().put("ticket", ticket))));
        return read(
                send(request.build()),
                body -> new LiveSession(
                        UUID.fromString(body.path("sessionId").asString()),
                        UUID.fromString(body.path("tenantId").asString()),
                        UUID.fromString(body.path("bookId").asString()),
                        Instant.parse(body.path("expiresAt").asString()),
                        "STAFF".equals(body.path("audience").asString(""))));
    }

    @Override
    public Optional<Changes> changes(UUID session, String cursor) {
        var request = request("/internal/v1/stream?session=" + session + "&cursor="
                        + URLEncoder.encode(cursor, StandardCharsets.UTF_8))
                .GET();
        return read(
                send(request.build()),
                body -> new Changes(
                        body.path("resnapshot").asBoolean(),
                        body.path("changes")
                                .valueStream()
                                .map(HttpLiveViews::change)
                                .toList(),
                        body.path("cursor").asString(),
                        body.path("asOf").asString()));
    }

    @Override
    public Optional<String> markets(UUID session, String eventId) {
        var request = request("/internal/v1/stream/events/" + UUID.fromString(eventId) + "/markets?session=" + session)
                .GET();
        return read(send(request.build()), JsonNode::toString);
    }

    @Override
    public TickerPage ticker(UUID tenantId, UUID bookId, List<UUID> sessions, String cursor) {
        var body = json.createObjectNode()
                .put("tenantId", tenantId.toString())
                .put("bookId", bookId.toString())
                .put("cursor", cursor);
        var ids = body.putArray("sessionIds");
        sessions.forEach(id -> ids.add(id.toString()));
        var request = request("/internal/v1/realtime/ticker-reads")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return read(
                        send(request.build()),
                        answer -> new TickerPage(
                                answer.path("resnapshot").asBoolean(),
                                answer.path("liveSessions")
                                        .valueStream()
                                        .map(id -> UUID.fromString(id.asString()))
                                        .toList(),
                                answer.path("entries")
                                        .valueStream()
                                        .map(entry -> new TickerEntry(
                                                entry.path("eventId").asString(null),
                                                entry.path("marketId").asString(null),
                                                entry.path("profileId").asString(null),
                                                entry.toString()))
                                        .toList(),
                                answer.path("cursor").asString()))
                .orElseThrow(HttpLiveViews::unavailable);
    }

    /** An answer that cannot be read is no answer. */
    private static <T> Optional<T> read(Optional<JsonNode> answer, Function<JsonNode, T> reading) {
        try {
            return answer.map(reading);
        } catch (IllegalArgumentException | DateTimeException | JacksonException damaged) {
            throw unavailable();
        }
    }

    private static Change change(JsonNode node) {
        JsonNode event = node.path("event");
        boolean gone = !event.isObject();
        return new Change(
                node.path("sequence").asLong(),
                node.path("eventId").asString(),
                gone ? null : event.toString(),
                text(event, "sportingStatus"),
                text(event.path("sport"), "id"),
                text(event.path("competition"), "id"),
                text(event.path("season"), "id"),
                null);
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).isString() ? node.path(field).asString() : null;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base.toString().replaceAll("/$", "") + path))
                .timeout(deadline)
                .header("Authorization", "Bearer " + token);
    }

    /** Empty for "there is no such thing"; anything else that is not an answer is unavailable. */
    private Optional<JsonNode> send(HttpRequest request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call must not run inside a database transaction");
        }
        // One deadline for the whole exchange, the body included.
        var exchange = client.sendAsync(
                request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_REPLY));
        try {
            var response = exchange.get(deadline.toNanos(), TimeUnit.NANOSECONDS);
            return switch (response.statusCode()) {
                case 200 -> Optional.of(json.readTree(response.body()));
                case 404 -> Optional.empty();
                case 400 -> throw Problem.invalid("INVALID_CURSOR", "The cursor cannot be continued from");
                default -> throw unavailable();
            };
        } catch (TimeoutException | ExecutionException | JacksonException failed) {
            exchange.cancel(true);
            throw unavailable();
        } catch (InterruptedException interrupted) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "UPSTREAM_UNAVAILABLE", "The view gave no answer", true);
    }
}
