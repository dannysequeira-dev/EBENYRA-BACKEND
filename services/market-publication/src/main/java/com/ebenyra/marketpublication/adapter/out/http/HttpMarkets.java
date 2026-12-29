package com.ebenyra.marketpublication.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketpublication.application.port.Markets;
import com.ebenyra.marketpublication.domain.PricedMarket;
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

/** Reads a market definition from its owner. Only the owner's own NOT_FOUND means absence. */
public final class HttpMarkets implements Markets {

    private final RestClient client;
    private final JsonMapper json;

    public HttpMarkets(URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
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
    public Optional<Definition> find(UUID tenantId, UUID bookId, UUID marketId) {
        return read(
                "/internal/v1/markets/{id}?tenantId={tenant}&bookId={book}",
                answer -> {
                    if (!marketId.toString().equals(answer.path("id").asString(""))
                            || !answer.path("revision").isInt()
                            // An answer without a state is damaged, and no refusal may be built on it.
                            || answer.path("state").asString("").isEmpty()) {
                        throw unavailable();
                    }
                    return new Definition(
                            answer.path("state").asString(""),
                            answer.path("revision").asInt(),
                            typing(answer),
                            event(answer));
                },
                marketId,
                tenantId,
                bookId);
    }

    private static UUID event(JsonNode answer) {
        String id = answer.path("event").path("id").asString("");
        return id.isEmpty() ? null : UUID.fromString(id);
    }

    private static PricedMarket.Typing typing(JsonNode answer) {
        JsonNode template = answer.path("template");
        String period = answer.path("periodCode").asString("");
        String sport = answer.path("sport").path("id").asString("");
        if (!template.path("revision").isInt()
                || sport.isEmpty()
                || template.path("id").asString("").isEmpty()
                || period.isEmpty()) {
            return null;
        }
        return new PricedMarket.Typing(
                UUID.fromString(sport),
                UUID.fromString(template.path("id").asString()),
                template.path("revision").asInt(),
                period);
    }

    private <T> Optional<T> read(String path, java.util.function.Function<JsonNode, T> mapper, Object... variables) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            var request = client.get().uri(path, variables);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode answer = json.readTree(response.getBody().readAllBytes());
                if (status == 404 && "NOT_FOUND".equals(answer.path("code").asString(""))) {
                    return Optional.<T>empty();
                }
                if (status != 200) {
                    throw unavailable();
                }
                return Optional.of(mapper.apply(answer));
            });
        } catch (RestClientException
                | JacksonException
                | IllegalArgumentException
                | java.time.format.DateTimeParseException failed) {
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "MARKETS_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
