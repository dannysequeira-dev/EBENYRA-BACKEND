package com.ebenyra.tradingoperations.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads a market's definition from S10 with this service's read-only credential. */
public final class HttpMarketDefinitions implements MarketDefinitions {

    private static final Logger LOG = LoggerFactory.getLogger(HttpMarketDefinitions.class);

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
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.client = builder.clone()
                .requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        this.json = json;
    }

    @Override
    public Optional<MarketDefinition> find(Scope scope, UUID marketId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            var request = client.get()
                    .uri(
                            "/internal/v1/markets/{id}?tenantId={tenant}&bookId={book}",
                            marketId,
                            scope.tenantId(),
                            scope.bookId());
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode answer = json.readTree(response.getBody().readAllBytes());
                if (status == 404 && "NOT_FOUND".equals(answer.path("code").asString(""))) {
                    return Optional.empty();
                }
                if (status != 200
                        || !marketId.toString().equals(answer.path("id").asString(""))) {
                    LOG.warn("No definition of market {}: the owner answered {}", marketId, status);
                    throw unavailable();
                }
                return Optional.of(definition(answer));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            LOG.warn(
                    "No definition of market {}: {}",
                    marketId,
                    failed.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static MarketDefinition definition(JsonNode answer) {
        String period = answer.path("periodCode").asString("");
        String state = answer.path("state").asString("");
        if (period.isEmpty() || state.isEmpty() || !answer.path("revision").isInt()) {
            throw unavailable();
        }
        Map<String, String> specifiers = new HashMap<>();
        answer.path("specifiers")
                .forEach(specifier -> specifiers.put(
                        specifier.path("name").asString(""),
                        specifier.path("value").asString("")));
        return new MarketDefinition(
                UUID.fromString(answer.path("event").path("id").asString("")),
                UUID.fromString(answer.path("template").path("id").asString("")),
                period,
                specifiers,
                state,
                answer.path("revision").asInt());
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "MARKETS_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
