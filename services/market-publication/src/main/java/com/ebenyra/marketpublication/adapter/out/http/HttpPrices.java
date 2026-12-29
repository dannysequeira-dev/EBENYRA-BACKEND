package com.ebenyra.marketpublication.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketpublication.application.port.Prices;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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

/** Reads calculated prices from their owner. Only the owner's own NOT_FOUND means absence. */
public final class HttpPrices implements Prices {

    private final RestClient client;
    private final JsonMapper json;

    public HttpPrices(URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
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
    public Optional<List<PricedMarket>> generation(UUID tenantId, UUID bookId, UUID generationId) {
        return read(
                "/internal/v1/price-generations/{id}?tenantId={tenant}&bookId={book}",
                answer -> {
                    if (!generationId
                                    .toString()
                                    .equals(answer.path("generationId").asString(""))
                            || !answer.path("batches").isArray()
                            || answer.path("batches").isEmpty()) {
                        throw unavailable();
                    }
                    List<PricedMarket> prices = new ArrayList<>();
                    answer.path("batches").forEach(batch -> {
                        PricedMarket price = price(batch);
                        if (!price.generationId().equals(generationId)) {
                            throw unavailable();
                        }
                        prices.add(price);
                    });
                    return prices;
                },
                generationId,
                tenantId,
                bookId);
    }

    @Override
    public Optional<Long> currentVersion(UUID tenantId, UUID bookId, UUID profileId, UUID marketId) {
        return read(
                "/internal/v1/prices/{market}?tenantId={tenant}&bookId={book}&profileId={profile}",
                answer -> {
                    PricedMarket price = price(answer);
                    if (!price.marketId().equals(marketId) || !price.profileId().equals(profileId)) {
                        throw unavailable();
                    }
                    return price.version();
                },
                marketId,
                tenantId,
                bookId,
                profileId);
    }

    private static String text(JsonNode node, String name) {
        String text = node.path(name).asString("");
        if (text.isEmpty()) {
            throw unavailable();
        }
        return text;
    }

    /** Unknown when the owner did not state what a price other than a typed or modelled one rests on. */
    private static PricedMarket.Lineage lineage(JsonNode batch) {
        String strategy = text(batch, "strategy");
        boolean derived = "REFERENCE".equals(strategy) || "MANUAL_ONE_SIDE".equals(strategy);
        // Every reference states its origin, so one without it was stored before the origin was kept.
        if (derived && !batch.has("referencedAt")
                || "REFERENCE".equals(strategy)
                        && batch.path("referencedAt").asString("").isEmpty()) {
            return null;
        }
        String referenced = batch.path("referencedAt").asString("");
        return new PricedMarket.Lineage(
                batch.path("modelId").isString() ? batch.path("modelId").asString() : null,
                batch.path("modelVersion").isInt() ? batch.path("modelVersion").asInt() : null,
                batch.path("policyVersion").asLong(),
                referenced.isEmpty() ? null : Instant.parse(referenced));
    }

    /** Absent for a price that no main line shaped. */
    private static PricedMarket.Main main(JsonNode batch) {
        JsonNode calibration = batch.path("calibration");
        if (!calibration.isObject()) {
            return null;
        }
        if (!calibration.path("mainVersion").isIntegralNumber()) {
            throw unavailable();
        }
        return new PricedMarket.Main(
                UUID.fromString(calibration.path("mainMarketId").asString("")),
                calibration.path("mainVersion").asLong());
    }

    private static PricedMarket price(JsonNode batch) {
        if (!batch.path("version").isIntegralNumber()
                || !batch.path("marketRevision").isInt()
                || !batch.path("selections").isArray()
                || batch.path("selections").isEmpty()) {
            throw unavailable();
        }
        List<PricedMarket.Selection> selections = new ArrayList<>();
        batch.path("selections")
                .forEach(selection -> selections.add(new PricedMarket.Selection(
                        text(selection, "key"), text(selection, "american"), text(selection, "decimal"))));
        return new PricedMarket(
                UUID.fromString(batch.path("marketId").asString("")),
                UUID.fromString(batch.path("profileId").asString("")),
                UUID.fromString(batch.path("generationId").asString("")),
                batch.path("version").asLong(),
                batch.path("marketRevision").asInt(),
                UUID.fromString(batch.path("eventId").asString("")),
                Instant.parse(batch.path("validUntil").asString("")),
                selections,
                batch.toString(),
                lineage(batch),
                batch.path("pricedEventRevision").isInt()
                        ? batch.path("pricedEventRevision").asInt()
                        : null,
                main(batch),
                batch.path("line").asString(null),
                null);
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
        return new Problem(ErrorKind.UNAVAILABLE, "PRICES_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
