package com.ebenyra.experiencequery.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.TradingFeed;
import com.ebenyra.experiencequery.domain.FeedTransition;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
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

/** S13's feed, read with a credential of this service that may only read trading. */
public final class HttpTradingFeed implements TradingFeed {

    // 200 instructions of 50 markets fit well within it.
    private static final int MAX_BODY = 16_777_216;

    private final RestClient client;
    private final JsonMapper json;

    public HttpTradingFeed(
            URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("The trading URL and credential are required");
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
    public List<FeedTransition> transitions(Scope scope, Instant since, long after) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            return client.get()
                    .uri(
                            "/internal/v1/trading/ticker-feed?tenantId={tenant}&bookId={book}&since={since}"
                                    + "&after={after}&limit={limit}",
                            scope.tenantId(),
                            scope.bookId(),
                            since,
                            after,
                            PAGE)
                    .exchange((sent, response) -> {
                        byte[] bytes = response.getBody().readNBytes(MAX_BODY + 1);
                        if (response.getStatusCode().value() != 200 || bytes.length > MAX_BODY) {
                            throw unavailable();
                        }
                        return json.readTree(bytes)
                                .path("data")
                                .valueStream()
                                .map(HttpTradingFeed::transition)
                                .toList();
                    });
        } catch (RestClientException | JacksonException | IllegalArgumentException | DateTimeException failed) {
            throw unavailable();
        }
    }

    private static FeedTransition transition(JsonNode node) {
        JsonNode instruction = node.path("instruction");
        JsonNode publication = instruction.path("publication");
        List<JsonNode> moves = java.util.stream.Stream.concat(
                        java.util.stream.Stream.of(publication.path("move")),
                        publication.path("followed").valueStream())
                .filter(JsonNode::isObject)
                .toList();
        return new FeedTransition(
                node.path("sequence").asLong(),
                node.path("state").asString(""),
                node.path("code").asString(null),
                Instant.parse(node.path("recordedAt").asString("")),
                UUID.fromString(instruction.path("id").asString("")),
                UUID.fromString(instruction.path("profileId").asString("")),
                id(publication, "eventId"),
                node.path("actor").asString(""),
                instruction.path("reason").asString(""),
                id(instruction, "generationId"),
                instruction
                        .path("markets")
                        .valueStream()
                        .map(market -> market(market, instruction.path("prices"), moves))
                        .toList());
    }

    private static FeedTransition.Market market(JsonNode market, JsonNode prices, List<JsonNode> moves) {
        UUID id = UUID.fromString(market.path("marketId").asString(""));
        JsonNode price = prices.valueStream()
                .filter(candidate ->
                        id.toString().equals(candidate.path("marketId").asString("")))
                .findFirst()
                .orElse(null);
        UUID movedFrom = moves.stream()
                .filter(move -> id.toString().equals(move.path("toMarketId").asString("")))
                .findFirst()
                .map(move -> id(move, "fromMarketId"))
                .orElse(null);
        return new FeedTransition.Market(
                id,
                market.path("strategy").asString(""),
                market.path("source").asString(null),
                movedFrom,
                price == null ? null : id(price, "eventId"),
                price == null ? null : price.path("line").asString(null),
                price == null
                        ? List.of()
                        : price.path("selections")
                                .valueStream()
                                .map(selection -> new OfferRow.Selection(
                                        selection.path("key").asString(""),
                                        selection.path("american").asString(""),
                                        selection.path("decimal").asString("")))
                                .toList(),
                price != null);
    }

    private static UUID id(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? UUID.fromString(value.asString()) : null;
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "OWNER_UNAVAILABLE", "Trading gave no usable feed", true);
    }
}
