package com.ebenyra.tradingoperations.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.application.port.LinePrices;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.Priced;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks S12 for a calculation. Only a refusal that S12 states itself and marks as not retryable rejects an
 * instruction; anything else, a refused credential included, leaves the outcome unknown.
 */
public final class HttpPricing implements Pricing, LinePrices {

    private static final Logger LOG = LoggerFactory.getLogger(HttpPricing.class);

    private final RestClient client;
    private final JsonMapper json;

    public HttpPricing(URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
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
    public Outcome calculate(Scope scope, Instruction instruction) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call must not run inside a database transaction");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", scope.tenantId());
        body.put("bookId", scope.bookId());
        body.put("profileId", instruction.profileId());
        body.put("idempotencyKey", "trading-" + instruction.id());
        body.put("reason", instruction.reason());
        body.put("policyVersion", instruction.policyVersion());
        // A price that a person states is as old as the instruction, however late pricing is reached: it is not to be
        // taken for one stated after the event changed.
        body.put(
                "markets",
                instruction.markets().stream()
                        .map(market -> stated(market, instruction.receivedAt()))
                        .toList());
        try {
            var request = client.post()
                    .uri("/internal/v1/price-calculations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(body));
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode answer = json.readTree(response.getBody().readAllBytes());
                if (status == 200) {
                    return calculated(instruction, answer);
                }
                String code = answer.path("code").asString("");
                if (refusal(status, code) && !answer.path("retryable").asBoolean(false)) {
                    return new Outcome.Refused(code);
                }
                LOG.warn("No outcome for instruction {}: pricing answered {} {}", instruction.id(), status, code);
                throw unavailable();
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            LOG.warn(
                    "No outcome for instruction {}: {}",
                    instruction.id(),
                    failed.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static MarketChange stated(MarketChange market, Instant received) {
        boolean byHand = market.strategy() == MarketChange.Strategy.MANUAL
                || market.strategy() == MarketChange.Strategy.MANUAL_ONE_SIDE;
        if (!byHand || market.quotedAt() != null) {
            return market;
        }
        return new MarketChange(
                market.marketId(),
                market.marketRevision(),
                market.strategy(),
                market.selections(),
                market.expectedVersion(),
                market.modelId(),
                market.modelVersion(),
                market.source(),
                received,
                market.quotedLine(),
                market.redistribute(),
                market.mainMarketId());
    }

    /**
     * A 404 counts only when pricing itself names a missing thing. Two conflicts say that pricing already holds an
     * effect of the key, which is no refusal of it.
     */
    private static boolean refusal(int status, String code) {
        if (status == 404) {
            return "NOT_FOUND".equals(code);
        }
        return (status == 400 || status == 409)
                && !code.isBlank()
                && !"IDEMPOTENCY_CONFLICT".equals(code)
                && !"DUPLICATE_EFFECT".equals(code);
    }

    private Outcome calculated(Instruction instruction, JsonNode answer) {
        if (!answer.path("batches").isArray() || answer.path("batches").isEmpty()) {
            LOG.warn("No outcome for instruction {}: pricing answered other prices", instruction.id());
            throw unavailable();
        }
        List<Priced> prices = new ArrayList<>();
        answer.path("batches")
                .forEach(batch -> prices.add(new Priced(
                        UUID.fromString(batch.path("marketId").asString("")),
                        batch.path("version").asLong(),
                        batch.path("overround").asString(""),
                        batch.path("policyVersion").asLong(),
                        batch.path("ladderVersion").asString(""),
                        batch.path("modelId").isString()
                                ? UUID.fromString(batch.path("modelId").asString(""))
                                : null,
                        batch.path("modelVersion").isInt()
                                ? batch.path("modelVersion").asInt()
                                : null,
                        batch.path("rule").asString(""),
                        batch.path("artifactHash").asString(null),
                        batch.path("eventId").isString()
                                ? UUID.fromString(batch.path("eventId").asString(""))
                                : null,
                        batch.path("line").asString(null),
                        batch.path("selections")
                                .valueStream()
                                .map(selection -> new Priced.Selection(
                                        selection.path("key").asString(""),
                                        selection.path("american").asString(""),
                                        selection.path("decimal").asString("")))
                                .toList())));
        // Exactly the asked markets, each one version after the expected one; an alternate line may have been left out.
        Set<UUID> leftOut = answer.path("refused")
                .valueStream()
                .map(line -> UUID.fromString(line.path("marketId").asString("")))
                .collect(Collectors.toSet());
        Map<UUID, Long> asked = new java.util.HashMap<>();
        instruction.markets().stream()
                .filter(change ->
                        change.strategy() != MarketChange.Strategy.DERIVED || !leftOut.contains(change.marketId()))
                .forEach(change -> asked.put(change.marketId(), change.expectedVersion() + 1));
        Map<UUID, Long> written = new java.util.HashMap<>();
        prices.forEach(priced -> written.put(priced.marketId(), priced.version()));
        // The publication follows the event of the prices, so prices of another event must never reach it.
        if (instruction.publication() != null
                && answer.path("batches")
                        .valueStream()
                        .anyMatch(batch -> !instruction
                                .publication()
                                .eventId()
                                .toString()
                                .equals(batch.path("eventId").asString("")))) {
            return new Outcome.Refused("EVENT_MISMATCH");
        }
        if (!asked.equals(written) || prices.size() != asked.size()) {
            LOG.warn("No outcome for instruction {}: pricing answered other prices", instruction.id());
            throw unavailable();
        }
        return new Outcome.Calculated(
                UUID.fromString(answer.path("generationId").asString("")), prices);
    }

    @Override
    public Held held(Scope scope, UUID profileId, UUID marketId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            var request = client.get()
                    .uri(
                            "/internal/v1/prices/{market}?tenantId={tenant}&bookId={book}&profileId={profile}",
                            marketId,
                            scope.tenantId(),
                            scope.bookId(),
                            profileId);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode answer = json.readTree(response.getBody().readAllBytes());
                if (status == 404 && "NOT_FOUND".equals(answer.path("code").asString(""))) {
                    return new Held(0, false);
                }
                if (status != 200 || !answer.path("version").isIntegralNumber()) {
                    throw unavailable();
                }
                return new Held(
                        answer.path("version").asLong(),
                        answer.path("calibration").isObject());
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "PRICING_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
