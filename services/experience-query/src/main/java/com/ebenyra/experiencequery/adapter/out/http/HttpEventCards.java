package com.ebenyra.experiencequery.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.EventCards;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads an event of S07 at one revision with this service's read-only credential. */
public final class HttpEventCards implements EventCards {

    private static final int MAX_BODY = 65536;

    private final RestClient client;
    private final JsonMapper json;

    public HttpEventCards(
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
    public Optional<EventCard> find(Scope scope, UUID eventId, int revision) {
        return read(
                        "/internal/v1/events/{id}?tenantId={tenant}&bookId={book}&revision={revision}",
                        eventId,
                        scope.tenantId(),
                        scope.bookId(),
                        revision)
                .map(body -> card(body, eventId, revision));
    }

    private static EventCard card(JsonNode body, UUID eventId, int revision) {
        if (!eventId.toString().equals(body.path("id").asString(""))
                || body.path("revision").asInt(-1) != revision
                || !body.path("participants").isArray()) {
            throw unavailable();
        }
        List<EventCard.Participant> participants = new ArrayList<>();
        for (JsonNode one : body.path("participants")) {
            String role = one.path("role").asString("");
            if (role.isEmpty()) {
                throw unavailable();
            }
            participants.add(new EventCard.Participant(required(one.path("participant")), role));
        }
        JsonNode start = body.path("scheduledStart");
        return new EventCard(
                eventId,
                revision,
                required(body.path("sport")),
                optional(body.path("competition")),
                optional(body.path("season")),
                start.isString() ? Instant.parse(start.asString()) : null,
                participants);
    }

    private static EventCard.Ref optional(JsonNode node) {
        return node.isNull() || node.isMissingNode() ? null : required(node);
    }

    private static EventCard.Ref required(JsonNode node) {
        if (!node.path("id").isString() || !node.path("revision").isInt()) {
            throw unavailable();
        }
        return new EventCard.Ref(
                UUID.fromString(node.path("id").asString()),
                node.path("revision").asInt());
    }

    /** Only the owner's own NOT_FOUND means absence. */
    private Optional<JsonNode> read(String path, Object... values) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            return client.get().uri(path, values).exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                byte[] bytes = response.getBody().readNBytes(MAX_BODY + 1);
                if (bytes.length > MAX_BODY) {
                    throw unavailable();
                }
                JsonNode body = json.readTree(bytes);
                if (status == 404 && "NOT_FOUND".equals(body.path("code").asString(""))) {
                    return Optional.<JsonNode>empty();
                }
                if (status != 200) {
                    throw new Problem(
                            ErrorKind.UNAVAILABLE, "OWNER_UNAVAILABLE", "The event owner answered " + status, true);
                }
                return Optional.of(body);
            });
        } catch (RestClientException | JacksonException failed) {
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "OWNER_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
