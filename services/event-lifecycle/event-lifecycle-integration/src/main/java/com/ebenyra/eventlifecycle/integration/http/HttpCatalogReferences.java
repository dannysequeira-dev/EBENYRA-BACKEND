package com.ebenyra.eventlifecycle.integration.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.domain.service.dto.message.CatalogEntry;
import com.ebenyra.eventlifecycle.domain.service.ports.output.CatalogReferences;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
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

/**
 * Reads pinned revisions from the sports catalog with this service's read-only credential. Only the owner's own
 * NOT_FOUND means absence; every other failure is unavailability, so that nothing is accepted on a guess. It refuses
 * to run inside a database transaction.
 */
public final class HttpCatalogReferences implements CatalogReferences {

    private final RestClient catalog;
    private final JsonMapper json;

    public HttpCatalogReferences(
            URI url,
            String token,
            Duration connectTimeout,
            Duration readTimeout,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("The catalog URL and credential are required");
        }
        transport.requireSecureTarget(url);
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.catalog = builder.clone()
                .requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        this.json = json;
    }

    @Override
    public Optional<CatalogEntry> read(UUID tenantId, UUID bookId, String collection, UUID id, int revision) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            RestClient.RequestHeadersSpec<?> request = catalog.get()
                    .uri(
                            "/internal/v1/catalog/{collection}/{id}?tenantId={tenant}&bookId={book}"
                                    + "&revision={revision}",
                            collection,
                            id,
                            tenantId,
                            bookId,
                            revision);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode body = json.readTree(response.getBody().readAllBytes());
                if (status == 404 && "NOT_FOUND".equals(body.path("code").asString(""))) {
                    return Optional.<CatalogEntry>empty();
                }
                if (status != 200) {
                    throw unavailable();
                }
                return Optional.of(entry(body));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            throw unavailable();
        }
    }

    private static CatalogEntry entry(JsonNode body) {
        JsonNode entry = body.path("entry");
        JsonNode revision = body.path("revision");
        JsonNode definition = revision.path("definition");
        List<UUID> members = new ArrayList<>();
        definition.path("participantIds").forEach(member -> members.add(UUID.fromString(member.asString())));
        definition.path("rosterIds").forEach(member -> members.add(UUID.fromString(member.asString())));
        JsonNode parent = entry.path("parentId");
        JsonNode type = definition.path("type");
        JsonNode archived = entry.path("archived");
        JsonNode active = entry.path("activeRevision");
        JsonNode number = revision.path("revision");
        // An answer without what decides usability is no answer.
        if (!archived.isBoolean() || !active.isInt() || !number.isInt()) {
            throw unavailable();
        }
        return new CatalogEntry(
                UUID.fromString(entry.path("id").asString("")),
                parent.isString() ? UUID.fromString(parent.asString()) : null,
                archived.asBoolean(),
                active.asInt(),
                number.asInt(),
                revision.path("state").asString(""),
                type.isString() ? type.asString() : null,
                members);
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "CATALOG_UNAVAILABLE", "The catalog gave no usable answer", true);
    }
}
