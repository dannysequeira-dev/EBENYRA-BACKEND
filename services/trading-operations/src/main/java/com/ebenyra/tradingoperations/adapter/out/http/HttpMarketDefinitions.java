package com.ebenyra.tradingoperations.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.application.port.FamilyMarkets;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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

/** Reads a market's definition from S10 with this service's read-only credential. */
public final class HttpMarketDefinitions implements MarketDefinitions, FamilyMarkets {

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

    @Override
    public Map<String, LineMarket> lines(Scope scope, UUID mainMarketId, List<String> lines) {
        Map<String, LineMarket> found = new LinkedHashMap<>();
        if (lines.isEmpty()) {
            return found;
        }
        JsonNode main = body(client.get()
                .uri(
                        "/internal/v1/markets/{id}?tenantId={tenant}&bookId={book}",
                        mainMarketId,
                        scope.tenantId(),
                        scope.bookId()));
        List<JsonNode> others = ofEvent(scope, main);
        for (String line : lines) {
            var existing = others.stream()
                    .filter(market -> sameBut(main, market, line))
                    .findFirst();
            try {
                if (existing.isEmpty()) {
                    found.put(line, create(scope, main, line));
                } else if ("DEFINED".equals(existing.get().path("state").asString(""))) {
                    found.put(line, lineMarket(existing.get()));
                }
            } catch (Problem refused) {
                // One line that cannot be had does not hold back its main line; an outage does.
                if (refused.kind() == ErrorKind.UNAVAILABLE) {
                    throw refused;
                }
                LOG.warn("No market of line {}: {}", line, refused.code());
            }
        }
        return found;
    }

    private List<JsonNode> ofEvent(Scope scope, JsonNode main) {
        String event = main.path("event").path("id").asString("");
        List<JsonNode> markets = new ArrayList<>();
        String after = "";
        do {
            JsonNode page = body(client.get()
                    .uri(
                            "/internal/v1/markets?tenantId={tenant}&bookId={book}&eventId={event}&limit=100" + after,
                            scope.tenantId(),
                            scope.bookId(),
                            event));
            page.path("items").forEach(markets::add);
            String next = page.path("next").asString("");
            after = next.isEmpty() ? "" : "&after=" + UUID.fromString(next);
        } while (!after.isEmpty());
        return markets;
    }

    private static boolean sameBut(JsonNode main, JsonNode other, String line) {
        if (!other.path("template").path("id").equals(main.path("template").path("id"))
                || !other.path("periodCode").equals(main.path("periodCode"))) {
            return false;
        }
        Map<String, String> wanted = specifiers(main);
        Map<String, String> found = specifiers(other);
        String stated = found.remove("line");
        wanted.remove("line");
        return stated != null && new BigDecimal(stated).compareTo(new BigDecimal(line)) == 0 && found.equals(wanted);
    }

    private static Map<String, String> specifiers(JsonNode market) {
        Map<String, String> values = new HashMap<>();
        market.path("specifiers")
                .forEach(specifier -> values.put(
                        specifier.path("name").asString(""),
                        specifier.path("value").asString("")));
        return values;
    }

    /** The market owner refuses a second market of one meaning, so a lost race is answered by reading again. */
    private LineMarket create(Scope scope, JsonNode main, String line) {
        Map<String, String> values = specifiers(main);
        values.put("line", line);
        Map<String, Object> command = new LinkedHashMap<>();
        command.put("tenantId", scope.tenantId());
        command.put("bookId", scope.bookId());
        command.put("idempotencyKey", "line-" + RequestHash.of(main.path("id").asString(""), line));
        command.put("reason", "alternate line of a family");
        command.put("eventId", main.path("event").path("id").asString(""));
        command.put("templateId", main.path("template").path("id").asString(""));
        command.put("periodCode", main.path("periodCode").asString(""));
        command.put(
                "specifiers",
                values.entrySet().stream()
                        .map(value -> Map.of("name", value.getKey(), "value", value.getValue()))
                        .toList());
        List<Map<String, Object>> selections = new ArrayList<>();
        main.path("selections").forEach(selection -> {
            Map<String, Object> copied = new LinkedHashMap<>();
            for (String field : new String[] {"outcome", "participantId"}) {
                if (selection.path(field).isString()) {
                    copied.put(field, selection.path(field).asString());
                }
            }
            selections.add(copied);
        });
        command.put("selections", selections);
        command.put("define", true);
        try {
            var request = client.post()
                    .uri("/internal/v1/markets")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(command));
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode answer = json.readTree(response.getBody().readAllBytes());
                if (status == 200 || status == 201) {
                    return lineMarket(answer);
                }
                String code = answer.path("code").asString("");
                if (status == 409 && "MARKET_ALREADY_EXISTS".equals(code)) {
                    return ofEvent(scope, main).stream()
                            .filter(market -> sameBut(main, market, line))
                            .findFirst()
                            .map(HttpMarketDefinitions::lineMarket)
                            .orElseThrow(HttpMarketDefinitions::unavailable);
                }
                if ((status == 400 || status == 409) && code.matches("[A-Z][A-Z_]{0,63}")) {
                    throw Problem.conflict(code, "The market owner refuses the line " + line);
                }
                LOG.warn("No market of line {}: the owner answered {}", line, status);
                throw unavailable();
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            LOG.warn("No market of line {}: {}", line, failed.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static LineMarket lineMarket(JsonNode market) {
        List<String> keys = new ArrayList<>();
        market.path("selections")
                .forEach(selection -> keys.add(selection.path("key").asString("")));
        if (!market.path("revision").isInt() || keys.isEmpty()) {
            throw unavailable();
        }
        return new LineMarket(
                UUID.fromString(market.path("id").asString("")),
                market.path("revision").asInt(),
                keys);
    }

    private JsonNode body(RestClient.RequestHeadersSpec<?> request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            return request.exchange((sent, response) -> {
                if (response.getStatusCode().value() != 200) {
                    throw unavailable();
                }
                return json.readTree(response.getBody().readAllBytes());
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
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
