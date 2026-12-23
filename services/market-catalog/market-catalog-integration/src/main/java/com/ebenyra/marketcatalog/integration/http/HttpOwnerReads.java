package com.ebenyra.marketcatalog.integration.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketcatalog.domain.service.dto.message.FixtureSnapshot;
import com.ebenyra.marketcatalog.domain.service.dto.message.SportSnapshot;
import com.ebenyra.marketcatalog.domain.service.ports.output.CatalogSports;
import com.ebenyra.marketcatalog.domain.service.ports.output.Fixtures;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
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
 * Reads the sports catalog and the fixtures from their owners, each with this service's read-only credential for it.
 * Only the owner's own NOT_FOUND means absence; every other failure is unavailability, so that nothing is accepted on a
 * guess. It refuses to run inside a database transaction.
 */
public final class HttpOwnerReads implements CatalogSports, Fixtures {

    /** Where an owner is and how long to wait for it. */
    public record Owner(URI url, String token, Duration connectTimeout, Duration readTimeout) {}

    private final RestClient catalog;
    private final RestClient events;
    private final JsonMapper json;

    public HttpOwnerReads(
            Owner catalog, Owner events, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        this.catalog = client(catalog, builder, transport);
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
    public Optional<SportSnapshot> sport(UUID tenantId, UUID bookId, UUID sportId, int revision) {
        return read(
                catalog,
                answer -> sport(sportId, answer),
                "/internal/v1/catalog/sports/{id}?tenantId={tenant}&bookId={book}&revision={revision}",
                sportId,
                tenantId,
                bookId,
                revision);
    }

    private SportSnapshot sport(UUID requested, JsonNode body) {
        JsonNode entry = body.path("entry");
        JsonNode revision = body.path("revision");
        JsonNode definition = revision.path("definition");
        JsonNode archived = entry.path("archived");
        JsonNode active = entry.path("activeRevision");
        JsonNode number = revision.path("revision");
        require(requested.toString().equals(entry.path("id").asString(""))
                && archived.isBoolean()
                && active.isInt()
                && number.isInt()
                && definition.path("periods").isArray());
        List<SportSnapshot.Period> periods = new ArrayList<>();
        definition.path("periods").forEach(period -> {
            JsonNode parent = period.path("parent");
            periods.add(new SportSnapshot.Period(
                    text(period, "code"),
                    parent.isString() ? parent.asString() : null,
                    period.path("clock").asString("")));
        });
        require(periods.stream().map(SportSnapshot.Period::code).distinct().count() == periods.size());
        return new SportSnapshot(
                requested,
                archived.asBoolean(),
                active.asInt(),
                number.asInt(),
                text(revision, "state"),
                periods,
                measures(definition.path("eventTypes")),
                measures(definition.path("statistics")));
    }

    private static List<SportSnapshot.Measure> measures(JsonNode list) {
        require(list.isArray());
        List<SportSnapshot.Measure> measures = new ArrayList<>();
        list.forEach(measure -> {
            require(measure.path("periods").isArray());
            List<String> periods = new ArrayList<>();
            measure.path("periods").forEach(period -> periods.add(period.asString()));
            JsonNode unit = measure.path("unit");
            measures.add(new SportSnapshot.Measure(
                    text(measure, "code"),
                    periods,
                    text(measure, "subject"),
                    unit.isString() ? unit.asString() : null));
        });
        require(measures.stream().map(SportSnapshot.Measure::code).distinct().count() == measures.size());
        return measures;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        require(value.isString());
        return value.asString();
    }

    private static void require(boolean complete) {
        if (!complete) {
            throw unavailable("CATALOG_UNAVAILABLE");
        }
    }

    @Override
    public Optional<FixtureSnapshot> current(UUID tenantId, UUID bookId, UUID eventId) {
        return read(
                events,
                answer -> fixture(eventId, answer),
                "/internal/v1/events/{id}?tenantId={tenant}&bookId={book}",
                eventId,
                tenantId,
                bookId);
    }

    private FixtureSnapshot fixture(UUID requested, JsonNode body) {
        JsonNode number = body.path("revision");
        JsonNode sport = body.path("sport");
        if (!requested.toString().equals(body.path("id").asString(""))
                || !number.isInt()
                || !body.path("status").isString()
                || !sport.path("revision").isInt()
                || !body.path("participants").isArray()
                || body.path("participants").isEmpty()) {
            throw unavailable("EVENTS_UNAVAILABLE");
        }
        List<UUID> sides = new ArrayList<>();
        List<UUID> players = new ArrayList<>();
        body.path("participants").forEach(participation -> {
            UUID side =
                    UUID.fromString(participation.path("participant").path("id").asString(""));
            sides.add(side);
            participation
                    .path("roster")
                    .forEach(player ->
                            players.add(UUID.fromString(player.path("id").asString(""))));
        });
        return new FixtureSnapshot(
                requested,
                number.asInt(),
                body.path("status").asString(""),
                UUID.fromString(sport.path("id").asString("")),
                sport.path("revision").asInt(),
                sides,
                players);
    }

    private <T> Optional<T> read(RestClient client, Function<JsonNode, T> answer, String path, Object... values) {
        String code = client == catalog ? "CATALOG_UNAVAILABLE" : "EVENTS_UNAVAILABLE";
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
                if (status == 404 && "NOT_FOUND".equals(body.path("code").asString(""))) {
                    return Optional.<T>empty();
                }
                if (status != 200) {
                    throw unavailable(code);
                }
                return Optional.of(answer.apply(body));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            throw unavailable(code);
        }
    }

    private static Problem unavailable(String code) {
        return new Problem(ErrorKind.UNAVAILABLE, code, "The owner gave no usable answer", true);
    }
}
