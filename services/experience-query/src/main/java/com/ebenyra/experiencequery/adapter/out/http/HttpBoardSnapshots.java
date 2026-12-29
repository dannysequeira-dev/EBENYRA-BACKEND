package com.ebenyra.experiencequery.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.BoardSnapshots;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.MarketType;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the board snapshot of S14 with this service's own credential. */
public final class HttpBoardSnapshots implements BoardSnapshots {

    private final RestClient client;
    private final JsonMapper json;

    public HttpBoardSnapshots(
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
    public Page page(Scope scope, UUID after) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        String query = "/internal/v1/board/snapshot?tenantId=" + scope.tenantId() + "&bookId=" + scope.bookId()
                + "&limit=20" + (after == null ? "" : "&after=" + after);
        try {
            return client.get().uri(query).exchange((sent, response) -> {
                if (response.getStatusCode().value() != 200) {
                    throw unavailable();
                }
                return read(json.readTree(response.getBody().readAllBytes()));
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            throw unavailable();
        }
    }

    private static Page read(JsonNode body) {
        if (!body.path("events").isArray()) {
            throw unavailable();
        }
        List<BoardRow> boards = new ArrayList<>();
        List<OfferRow> offers = new ArrayList<>();
        List<MainLine> mainLines = new ArrayList<>();
        for (JsonNode event : body.path("events")) {
            UUID id = uuid(event, "eventId");
            boards.add(new BoardRow(
                    id,
                    number(event, "revision"),
                    text(event, "intent"),
                    text(event, "sportingStatus"),
                    Math.toIntExact(number(event, "ownerRevision")),
                    event.path("authorityUntil").isString() ? instant(event, "authorityUntil") : null));
            if (!event.path("offers").isArray()) {
                throw unavailable();
            }
            // A publication owner from before main lines states none, which gives no line a role.
            if (event.has("mainLines") && !event.path("mainLines").isArray()) {
                throw unavailable();
            }
            for (JsonNode line : event.path("mainLines")) {
                if (!line.path("marketIds").isArray()) {
                    throw unavailable();
                }
                mainLines.add(new MainLine(
                        id,
                        uuid(line, "profileId"),
                        text(line, "familyId"),
                        uuid(line, "marketId"),
                        number(line, "pointerRevision"),
                        line.path("marketIds")
                                .valueStream()
                                .map(one -> UUID.fromString(one.asString()))
                                .toList(),
                        number(line, "revision")));
            }
            for (JsonNode offer : event.path("offers")) {
                offers.add(new OfferRow(
                        id,
                        uuid(offer, "profileId"),
                        uuid(offer, "marketId"),
                        number(offer, "revision"),
                        text(offer, "state"),
                        number(offer, "boardRevision"),
                        uuid(offer, "generationId"),
                        number(offer, "priceVersion"),
                        number(offer, "marketRevision"),
                        instant(offer, "validUntil"),
                        offer.path("selections")
                                .valueStream()
                                .map(selection -> new OfferRow.Selection(
                                        text(selection, "key"),
                                        text(selection, "american"),
                                        text(selection, "decimal")))
                                .toList(),
                        offer.path("line").asString(null),
                        offer.path("mainMarketId").isString() ? uuid(offer, "mainMarketId") : null,
                        offer.path("sportId").isString()
                                        && offer.path("templateId").isString()
                                ? new MarketType(
                                        uuid(offer, "sportId"),
                                        uuid(offer, "templateId"),
                                        Math.toIntExact(number(offer, "templateRevision")),
                                        text(offer, "periodCode"))
                                : null,
                        offer.path("cause").asString(null)));
            }
        }
        return new Page(boards, offers, mainLines, body.path("next").isString() ? uuid(body, "next") : null);
    }

    private static String text(JsonNode node, String field) {
        if (!node.path(field).isString()) {
            throw unavailable();
        }
        return node.path(field).asString();
    }

    private static long number(JsonNode node, String field) {
        if (!node.path(field).isIntegralNumber()) {
            throw unavailable();
        }
        return node.path(field).asLong();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static Instant instant(JsonNode node, String field) {
        return Instant.parse(text(node, field));
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "BOARD_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
