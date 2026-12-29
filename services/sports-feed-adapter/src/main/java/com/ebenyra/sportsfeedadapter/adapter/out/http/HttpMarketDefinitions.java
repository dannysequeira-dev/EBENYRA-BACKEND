package com.ebenyra.sportsfeedadapter.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.sportsfeedadapter.application.port.MarketDefinitions;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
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

/** Reads a market definition from its owner. Only the owner's own NOT_FOUND means absence. */
public final class HttpMarketDefinitions implements MarketDefinitions {

    private final RestClient client;
    private final JsonMapper json;

    public HttpMarketDefinitions(
            URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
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
    public Optional<Market> find(UUID tenantId, UUID bookId, UUID marketId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            var request = client.get()
                    .uri("/internal/v1/markets/{id}?tenantId={tenant}&bookId={book}", marketId, tenantId, bookId);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode body = json.readTree(response.getBody().readAllBytes());
                if (status == 404 && "NOT_FOUND".equals(body.path("code").asString(""))) {
                    return Optional.<Market>empty();
                }
                JsonNode event = body.path("event");
                if (status != 200
                        || !marketId.toString().equals(body.path("id").asString(""))
                        || !body.path("revision").isInt()
                        || !event.path("revision").isInt()
                        || !body.path("selections").isArray()) {
                    throw unavailable();
                }
                Set<String> keys = new HashSet<>();
                body.path("selections")
                        .forEach(selection -> keys.add(selection.path("key").asString("")));
                return Optional.of(new Market(
                        body.path("state").asString(""),
                        body.path("revision").asInt(),
                        UUID.fromString(event.path("id").asString("")),
                        event.path("revision").asInt(),
                        keys));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "MARKETS_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
