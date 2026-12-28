package com.ebenyra.tradingoperations.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.application.port.FollowReads;
import com.ebenyra.tradingoperations.application.port.RecalculationReads;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads, each with this service's own credential for that owner. */
public final class HttpFollowReads implements FollowReads, RecalculationReads {

    private static final Logger LOG = LoggerFactory.getLogger(HttpFollowReads.class);

    /** Where an owner is and the credential for it. */
    public record Owner(URI url, String token) {}

    private final RestClient feed;
    private final RestClient pricing;
    private final RestClient publication;
    private final RestClient models;
    private final JsonMapper json;

    public HttpFollowReads(
            Owner feed,
            Owner pricing,
            Owner publication,
            Owner models,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        this.feed = client(feed, builder, transport);
        this.pricing = client(pricing, builder, transport);
        this.publication = client(publication, builder, transport);
        this.models = client(models, builder, transport);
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
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(3));
        return builder.clone()
                .requestFactory(factory)
                .baseUrl(owner.url().toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token())
                .build();
    }

    private record Answer(int status, JsonNode body) {}

    @Override
    public List<Proposal> proposals(Scope scope, UUID marketId) {
        return proposals("proposals", scope, marketId);
    }

    @Override
    public List<Proposal> lineProposals(Scope scope, UUID anchorMarketId) {
        return proposals("line-proposals", scope, anchorMarketId);
    }

    private List<Proposal> proposals(String kind, Scope scope, UUID marketId) {
        Answer answer = get(
                feed,
                "/internal/v1/feed/markets/{market}/" + kind + "?tenantId={tenant}&bookId={book}",
                marketId,
                scope.tenantId(),
                scope.bookId());
        if (answer.status() != 200 || !answer.body().path("proposals").isArray()) {
            throw unavailable();
        }
        try {
            List<Proposal> proposals = new ArrayList<>();
            for (JsonNode receipt : answer.body().path("proposals")) {
                JsonNode proposal = receipt.path("proposal");
                List<MarketChange.Odds> selections = new ArrayList<>();
                receipt.path("selections")
                        .forEach(selection -> selections.add(new MarketChange.Odds(
                                selection.path("key").asString(""),
                                selection.path("odds").asString(""))));
                proposals.add(new Proposal(
                        proposal.path("providerId").asString(""),
                        proposal.path("streamId").asString(""),
                        proposal.path("messageId").asString(""),
                        receipt.path("marketRevision").asInt(),
                        "AMERICAN".equals(proposal.path("oddsFormat").asString("")),
                        selections,
                        Instant.parse(proposal.path("observedAt").asString("")),
                        Instant.parse(proposal.path("expiresAt").asString("")),
                        Instant.parse(receipt.path("receivedAt").asString("")),
                        proposal.path("mainLine").asString(null)));
            }
            return proposals;
        } catch (DateTimeParseException failed) {
            throw unavailable();
        }
    }

    @Override
    public long priceVersion(Scope scope, UUID profileId, UUID marketId) {
        Answer answer = get(
                pricing,
                "/internal/v1/prices/{market}?tenantId={tenant}&bookId={book}&profileId={profile}",
                marketId,
                scope.tenantId(),
                scope.bookId(),
                profileId);
        if (answer.status() == 404
                && "NOT_FOUND".equals(answer.body().path("code").asString(""))) {
            return 0;
        }
        return number(answer, "version");
    }

    @Override
    public long boardRevision(Scope scope, UUID eventId) {
        return number(
                get(
                        publication,
                        "/internal/v1/board/events/{event}?tenantId={tenant}&bookId={book}",
                        eventId,
                        scope.tenantId(),
                        scope.bookId()),
                "revision");
    }

    @Override
    public boolean offered(Scope scope, UUID profileId, UUID marketId) {
        Answer answer = get(
                publication,
                "/internal/v1/offers/{market}?tenantId={tenant}&bookId={book}&profileId={profile}",
                marketId,
                scope.tenantId(),
                scope.bookId(),
                profileId);
        if (answer.status() == 404
                && "NOT_FOUND".equals(answer.body().path("code").asString(""))) {
            return false;
        }
        if (answer.status() != 200 || !answer.body().path("available").isBoolean()) {
            throw unavailable();
        }
        return answer.body().path("available").asBoolean();
    }

    @Override
    public Optional<Price> price(Scope scope, UUID profileId, UUID marketId) {
        Answer answer = get(
                pricing,
                "/internal/v1/prices/{market}?tenantId={tenant}&bookId={book}&profileId={profile}",
                marketId,
                scope.tenantId(),
                scope.bookId(),
                profileId);
        if (answer.status() == 404
                && "NOT_FOUND".equals(answer.body().path("code").asString(""))) {
            return Optional.empty();
        }
        JsonNode body = answer.body();
        long version = number(answer, "version");
        long policy = number(answer, "policyVersion");
        List<MarketChange.Odds> selections = new ArrayList<>();
        body.path("selections")
                .forEach(selection -> selections.add(new MarketChange.Odds(
                        selection.path("key").asString(""),
                        selection.path("american").asString(""))));
        try {
            return Optional.of(new Price(
                    version,
                    body.path("strategy").asString(""),
                    body.path("modelId").isString()
                            ? UUID.fromString(body.path("modelId").asString(""))
                            : null,
                    body.path("modelVersion").isInt()
                            ? body.path("modelVersion").asInt()
                            : null,
                    policy,
                    body.path("pricedEventRevision").isInt()
                            ? body.path("pricedEventRevision").asInt()
                            : null,
                    Instant.parse(body.path("validUntil").asString("")),
                    body.path("calibration").isObject(),
                    selections));
        } catch (DateTimeParseException | IllegalArgumentException failed) {
            throw unavailable();
        }
    }

    @Override
    public long policyVersion(Scope scope) {
        return number(
                get(
                        pricing,
                        "/internal/v1/pricing-policies?tenantId={tenant}&bookId={book}",
                        scope.tenantId(),
                        scope.bookId()),
                "version");
    }

    @Override
    public Board board(Scope scope, UUID eventId) {
        Answer answer = get(
                publication,
                "/internal/v1/board/events/{event}?tenantId={tenant}&bookId={book}",
                eventId,
                scope.tenantId(),
                scope.bookId());
        return new Board(number(answer, "revision"), (int) number(answer, "eventRevision"));
    }

    @Override
    public Optional<Integer> covering(Scope scope, UUID modelId, int eventRevision) {
        Answer answer = get(
                models,
                "/internal/v1/models/{model}/covering?tenantId={tenant}&bookId={book}&eventRevision={revision}",
                modelId,
                scope.tenantId(),
                scope.bookId(),
                eventRevision);
        if (answer.status() == 409
                && "COVERAGE_MISMATCH".equals(answer.body().path("code").asString(""))) {
            return Optional.empty();
        }
        return Optional.of((int) number(answer, "version"));
    }

    private static long number(Answer answer, String field) {
        if (answer.status() != 200 || !answer.body().path(field).isIntegralNumber()) {
            LOG.warn("A read for following gave no {}: {}", field, answer.status());
            throw unavailable();
        }
        return answer.body().path(field).asLong();
    }

    private Answer get(RestClient client, String path, Object... values) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        try {
            var request = client.get().uri(path, values);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            Answer answer = request.exchange((sent, response) -> new Answer(
                    response.getStatusCode().value(),
                    json.readTree(response.getBody().readAllBytes())));
            // A 404 is an ordinary answer for a market that was never priced; anything else that is not 200 is not.
            if (answer.status() != 200 && answer.status() != 404 && answer.status() != 409) {
                LOG.warn("A read for following was answered {}", answer.status());
            }
            return answer;
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            LOG.warn("A read for following failed: {}", failed.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "SOURCE_UNAVAILABLE", "An owner gave no usable answer", true);
    }
}
