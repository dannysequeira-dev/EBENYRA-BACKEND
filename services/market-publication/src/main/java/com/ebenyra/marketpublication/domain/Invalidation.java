package com.ebenyra.marketpublication.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** What an owner stated that offered prices may no longer depend on. It only ever takes offers down. */
public record Invalidation(
        UUID eventId, Kind kind, String modelId, Integer modelVersion, Long policyVersion, Instant effectiveAt) {

    public enum Kind {
        MODEL_RETIRED,
        FEED_DEGRADED,
        POLICY_CHANGED
    }

    public Invalidation {
        Objects.requireNonNull(eventId);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(effectiveAt);
        if (kind == Kind.MODEL_RETIRED && (modelId == null || modelVersion == null)
                || kind == Kind.POLICY_CHANGED && policyVersion == null) {
            throw new IllegalArgumentException("The invalidation does not say what it is about");
        }
    }

    /** A price whose lineage is not known counts as depending on it. */
    public boolean covers(PricedMarket.Lineage lineage) {
        if (lineage == null) {
            return true;
        }
        return switch (kind) {
            case MODEL_RETIRED -> modelId.equals(lineage.modelId()) && modelVersion.equals(lineage.modelVersion());
            case POLICY_CHANGED -> lineage.policyVersion() == null || lineage.policyVersion() < policyVersion;
            // A reference states its source as free text, so no price resting on an earlier quote is trusted.
            case FEED_DEGRADED ->
                lineage.referencedAt() != null && !lineage.referencedAt().isAfter(effectiveAt);
        };
    }
}
