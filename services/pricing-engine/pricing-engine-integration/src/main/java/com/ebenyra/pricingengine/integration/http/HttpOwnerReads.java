package com.ebenyra.pricingengine.integration.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.pricingengine.domain.service.dto.message.ModelSnapshot;
import com.ebenyra.pricingengine.domain.service.dto.message.PinnedMarket;
import com.ebenyra.pricingengine.domain.service.ports.output.Fixtures;
import com.ebenyra.pricingengine.domain.service.ports.output.MarketDefinitions;
import com.ebenyra.pricingengine.domain.service.ports.output.ModelSnapshots;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads market definitions, approved model versions and fixtures from their owners, each with this service's read-only
 * credential for it. Only the market owner's own NOT_FOUND means absence; every other failure or incomplete answer
 * is a refusal, so that nothing is priced on a guess. It refuses to run inside a database transaction.
 */
public final class HttpOwnerReads implements MarketDefinitions, ModelSnapshots, Fixtures {

    /** Where an owner is and how long to wait for it. */
    public record Owner(URI url, String token, Duration connectTimeout, Duration readTimeout) {}

    private static final int MAX_SCENARIOS = 2_500;

    private final RestClient markets;
    private final RestClient models;
    private final RestClient events;
    private final JsonMapper json;

    public HttpOwnerReads(
            Owner markets,
            Owner models,
            Owner events,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        this.markets = client(markets, builder, transport);
        this.models = client(models, builder, transport);
        this.events = client(events, builder, transport);
        this.json = json;
    }

    private static RestClient client(Owner owner, RestClient.Builder builder, TransportPolicy transport) {
        if (owner.url() == null || owner.token() == null || owner.token().isBlank()) {
            throw new IllegalStateException("The owner URL and credential are required");
        }
        transport.requireSecureTarget(owner.url());
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(owner.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(owner.readTimeout());
        return builder.clone()
                .requestFactory(factory)
                .baseUrl(owner.url().toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token())
                .build();
    }

    @Override
    public Optional<PinnedMarket> find(UUID tenantId, UUID bookId, UUID marketId) {
        return read(
                markets,
                "MARKETS_UNAVAILABLE",
                answer -> market(marketId, answer),
                "/internal/v1/markets/{id}?tenantId={tenant}&bookId={book}",
                marketId,
                tenantId,
                bookId);
    }

    @Override
    public Optional<Fixtures.Fixture> current(UUID tenantId, UUID bookId, UUID eventId) {
        return read(
                events,
                "EVENTS_UNAVAILABLE",
                body -> fixture(eventId, body),
                "/internal/v1/events/{id}?tenantId={tenant}&bookId={book}",
                eventId,
                tenantId,
                bookId);
    }

    private Fixtures.Fixture fixture(UUID requested, JsonNode body) {
        require(
                requested.toString().equals(body.path("id").asString(""))
                        && body.path("revision").isInt()
                        && !body.path("statusChangedAt").asString("").isEmpty(),
                "EVENTS_UNAVAILABLE");
        return new Fixtures.Fixture(
                body.path("revision").asInt(),
                Instant.parse(body.path("statusChangedAt").asString("")));
    }

    private PinnedMarket market(UUID requested, JsonNode body) {
        JsonNode event = body.path("event");
        JsonNode template = body.path("template");
        require(
                requested.toString().equals(body.path("id").asString(""))
                        && body.path("revision").isInt()
                        && event.path("revision").isInt()
                        && template.path("revision").isInt()
                        && body.path("specifiers").isArray()
                        && body.path("selections").isArray(),
                "MARKETS_UNAVAILABLE");
        List<PinnedMarket.Specifier> specifiers = new ArrayList<>();
        body.path("specifiers")
                .forEach(specifier -> specifiers.add(new PinnedMarket.Specifier(
                        text(specifier, "name", "MARKETS_UNAVAILABLE"),
                        text(specifier, "kind", "MARKETS_UNAVAILABLE"),
                        text(specifier, "value", "MARKETS_UNAVAILABLE"))));
        List<PinnedMarket.Selection> selections = new ArrayList<>();
        body.path("selections").forEach(selection -> {
            JsonNode participant = selection.path("participantId");
            JsonNode outcome = selection.path("outcome");
            selections.add(new PinnedMarket.Selection(
                    text(selection, "key", "MARKETS_UNAVAILABLE"),
                    outcome.isString() ? outcome.asString() : null,
                    participant.isString() ? UUID.fromString(participant.asString()) : null));
        });
        return new PinnedMarket(
                requested,
                text(body, "state", "MARKETS_UNAVAILABLE"),
                body.path("revision").asInt(),
                UUID.fromString(text(event, "id", "MARKETS_UNAVAILABLE")),
                event.path("revision").asInt(),
                text(body, "periodCode", "MARKETS_UNAVAILABLE"),
                UUID.fromString(text(template, "id", "MARKETS_UNAVAILABLE")),
                template.path("revision").asInt(),
                specifiers,
                selections);
    }

    @Override
    public ModelSnapshot require(UUID tenantId, UUID bookId, UUID modelId, int version, int eventRevision) {
        return read(
                        models,
                        "MODEL_UNAVAILABLE",
                        body -> {
                            require(
                                    modelId.toString()
                                                    .equals(body.path("modelId").asString(""))
                                            && body.path("version").asInt() == version,
                                    "MODEL_UNAVAILABLE");
                            return model(body);
                        },
                        "/internal/v1/models/{id}/versions/{version}/snapshot"
                                + "?tenantId={tenant}&bookId={book}&eventRevision={revision}",
                        modelId,
                        version,
                        tenantId,
                        bookId,
                        eventRevision)
                .orElseThrow(Problem::notFound);
    }

    @Override
    public int covering(UUID tenantId, UUID bookId, UUID modelId, int eventRevision) {
        return read(
                        models,
                        "MODEL_UNAVAILABLE",
                        body -> {
                            require(
                                    modelId.toString()
                                                    .equals(body.path("modelId").asString(""))
                                            && body.path("version").isInt(),
                                    "MODEL_UNAVAILABLE");
                            return body.path("version").asInt();
                        },
                        "/internal/v1/models/{id}/covering"
                                + "?tenantId={tenant}&bookId={book}&eventRevision={revision}",
                        modelId,
                        tenantId,
                        bookId,
                        eventRevision)
                .orElseThrow(Problem::notFound);
    }

    private ModelSnapshot model(JsonNode body) {
        JsonNode coverage = body.path("coverage");
        JsonNode scenarios = body.path("scenarios");
        require(
                "APPROVED".equals(body.path("state").asString(""))
                        && "joint-count/1".equals(body.path("evaluator").asString(""))
                        && coverage.path("eventRevision").isInt()
                        && scenarios.isArray()
                        && !scenarios.isEmpty()
                        && scenarios.size() <= MAX_SCENARIOS,
                "MODEL_UNAVAILABLE");
        long denominator = Long.parseLong(text(body, "denominator", "MODEL_UNAVAILABLE"));
        List<ModelSnapshot.Score> scores = new ArrayList<>(scenarios.size());
        long total = 0;
        for (JsonNode scenario : scenarios) {
            require(scenario.path("home").isInt() && scenario.path("away").isInt(), "MODEL_UNAVAILABLE");
            long weight = Long.parseLong(text(scenario, "weight", "MODEL_UNAVAILABLE"));
            require(weight > 0 && weight <= denominator - total, "MODEL_UNAVAILABLE");
            total += weight;
            scores.add(new ModelSnapshot.Score(
                    scenario.path("home").asInt(), scenario.path("away").asInt(), weight));
        }
        require(total == denominator, "MODEL_UNAVAILABLE");
        return new ModelSnapshot(
                UUID.fromString(text(coverage, "eventId", "MODEL_UNAVAILABLE")),
                coverage.path("eventRevision").asInt(),
                text(coverage, "periodCode", "MODEL_UNAVAILABLE"),
                text(coverage, "statisticCode", "MODEL_UNAVAILABLE"),
                UUID.fromString(text(coverage, "homeParticipantId", "MODEL_UNAVAILABLE")),
                UUID.fromString(text(coverage, "awayParticipantId", "MODEL_UNAVAILABLE")),
                Instant.parse(text(coverage, "validUntil", "MODEL_UNAVAILABLE")),
                text(body, "artifactHash", "MODEL_UNAVAILABLE"),
                scores);
    }

    private static String text(JsonNode node, String field, String code) {
        JsonNode value = node.path(field);
        require(value.isString(), code);
        return value.asString();
    }

    private static void require(boolean complete, String code) {
        if (!complete) {
            throw unavailable(code);
        }
    }

    private <T> Optional<T> read(
            RestClient client, String code, Function<JsonNode, T> answer, String path, Object... values) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            RestClient.RequestHeadersSpec<?> request = client.get().uri(path, values);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode body = json.readTree(response.getBody().readAllBytes());
                String stated = body.path("code").asString("");
                if (status == 404 && "NOT_FOUND".equals(stated)) {
                    return Optional.<T>empty();
                }
                // The owner's own refusal of a version is passed on; it is not an outage.
                if (status == 409 && stated.matches("[A-Z][A-Z_]{0,63}")) {
                    throw Problem.conflict(stated, "The owner refuses this version for this use");
                }
                if (status != 200) {
                    throw unavailable(code);
                }
                return Optional.of(answer.apply(body));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException | DateTimeParseException failed) {
            throw unavailable(code);
        }
    }

    private static Problem unavailable(String code) {
        return new Problem(ErrorKind.UNAVAILABLE, code, "The owner gave no usable answer", true);
    }
}
