package com.ebenyra.infrastructure.outbox;

import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Returns only once the publication service has answered that it applied the invalidation. */
final class HttpInvalidationSink implements FactSink, AutoCloseable {

    private final HttpClient client;
    private final URI target;
    private final String token;
    private final JsonMapper json;

    HttpInvalidationSink(InvalidationProperties properties, TransportPolicy transport, JsonMapper json) {
        if (properties.token() == null || properties.token().isBlank()) {
            throw new IllegalStateException("The invalidation credential is required");
        }
        transport.requireSecureTarget(properties.url());
        this.client = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        this.target = properties.url().resolve("/internal/v1/invalidations");
        this.token = properties.token();
        this.json = json;
    }

    @Override
    public void send(Inbox.Fact fact, JsonNode record) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call must not run inside a database transaction");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", fact.eventId().toString());
        body.put("eventType", fact.eventType());
        body.put("tenantId", fact.tenantId().toString());
        body.put("bookId", String.valueOf(fact.bookId()));
        body.put("recordedAt", record.path("recorded_at").asString(""));
        body.put("payload", fact.payload());
        HttpRequest request = HttpRequest.newBuilder(target)
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        int status;
        try {
            status =
                    client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException failed) {
            throw new IllegalStateException("The invalidation was not acknowledged", failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The invalidation was not acknowledged", interrupted);
        }
        if (status / 100 != 2) {
            throw new IllegalStateException("The invalidation was refused with status " + status);
        }
    }

    @Override
    public void close() {
        client.shutdownNow();
    }
}
