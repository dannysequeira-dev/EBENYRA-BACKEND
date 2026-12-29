package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.InvalidationService;
import com.ebenyra.marketpublication.domain.Invalidation;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Each owner states only its own kind of invalidation, inside its own scopes. */
@RestController
public class InvalidationController {

    private record Source(String caller, Invalidation.Kind kind) {}

    private static final Map<String, Source> SOURCES = Map.of(
            "ModelVersionRetired", new Source("probability-model", Invalidation.Kind.MODEL_RETIRED),
            "FeedDegraded", new Source("sports-feed-adapter", Invalidation.Kind.FEED_DEGRADED),
            "PricingPolicyChanged", new Source("pricing-engine", Invalidation.Kind.POLICY_CHANGED));

    public record Statement(
            UUID eventId, String eventType, UUID tenantId, UUID bookId, String recordedAt, JsonNode payload) {}

    private final InvalidationService invalidations;

    public InvalidationController(InvalidationService invalidations) {
        this.invalidations = invalidations;
    }

    @PostMapping("/internal/v1/invalidations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void invalidate(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Statement statement) {
        caller.require("invalidations:write");
        if ("TradingSuspensionChanged".equals(statement.eventType())) {
            trading(caller, statement);
            return;
        }
        Source source = statement.eventType() == null ? null : SOURCES.get(statement.eventType());
        if (source == null || !source.caller().equals(caller.name())) {
            throw Problem.invalid("INVALID_REQUEST", "The caller does not state this invalidation");
        }
        if (statement.tenantId() == null || statement.bookId() == null || statement.payload() == null) {
            throw Problem.invalid("INVALID_REQUEST", "Scope and payload are required");
        }
        if (statement.eventId() == null || statement.recordedAt() == null) {
            throw Problem.invalid("INVALID_REQUEST", "The invalidation is incomplete");
        }
        caller.scope(statement.tenantId(), statement.bookId());
        Invalidation invalidation;
        try {
            JsonNode payload = statement.payload();
            invalidation = new Invalidation(
                    statement.eventId(),
                    source.kind(),
                    payload.path("modelId").isString() ? payload.path("modelId").asString() : null,
                    payload.path("version").isInt() ? payload.path("version").asInt() : null,
                    payload.path("policyVersion").isIntegralNumber()
                            ? payload.path("policyVersion").asLong()
                            : null,
                    OffsetDateTime.parse(statement.recordedAt()).toInstant());
        } catch (IllegalArgumentException | DateTimeParseException unusable) {
            throw Problem.invalid("INVALID_REQUEST", "The invalidation is incomplete");
        }
        invalidations.invalidate(new Scope(statement.tenantId(), statement.bookId()), invalidation);
    }

    private void trading(Caller caller, Statement statement) {
        if (!"trading-operations".equals(caller.name())) {
            throw Problem.invalid("INVALID_REQUEST", "The caller does not state this invalidation");
        }
        JsonNode payload = statement.payload();
        if (statement.tenantId() == null
                || statement.bookId() == null
                || payload == null
                || !payload.path("suspended").isBoolean()
                || payload.path("version").asLong(0) < 1) {
            throw Problem.invalid("INVALID_REQUEST", "The invalidation is incomplete");
        }
        caller.scope(statement.tenantId(), statement.bookId());
        UUID profile;
        UUID market;
        try {
            profile = UUID.fromString(payload.path("profileId").asString(""));
            market = UUID.fromString(payload.path("marketId").asString(""));
        } catch (IllegalArgumentException unusable) {
            throw Problem.invalid("INVALID_REQUEST", "The invalidation is incomplete");
        }
        invalidations.trading(
                new Scope(statement.tenantId(), statement.bookId()),
                profile,
                market,
                payload.path("version").asLong(),
                payload.path("suspended").asBoolean());
    }
}
