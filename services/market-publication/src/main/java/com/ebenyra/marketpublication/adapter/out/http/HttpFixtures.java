package com.ebenyra.marketpublication.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketpublication.application.port.Fixtures;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the sporting status of an event from its owner. Only the owner's own NOT_FOUND means absence. */
public final class HttpFixtures implements Fixtures {

    private final RestClient client;
    private final JsonMapper json;

    public HttpFixtures(URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("The owner URL and credential are required");
        }
        transport.requireSecureTarget(url);
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(2));
        this.client = builder.clone()
                .requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        this.json = json;
    }

    @Override
    public Optional<EventBoard.Sporting> find(UUID tenantId, UUID bookId, UUID eventId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            var request = client.get()
                    .uri("/internal/v1/events/{id}?tenantId={tenant}&bookId={book}", eventId, tenantId, bookId);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode body = json.readTree(response.getBody().readAllBytes());
                if (status == 404 && "NOT_FOUND".equals(body.path("code").asString(""))) {
                    return Optional.<EventBoard.Sporting>empty();
                }
                if (status != 200
                        || !eventId.toString().equals(body.path("id").asString(""))
                        || !body.path("revision").isInt()
                        || body.path("status").asString("").isEmpty()) {
                    throw unavailable();
                }
                return Optional.of(new EventBoard.Sporting(
                        body.path("status").asString(""), body.path("revision").asInt()));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "EVENTS_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
