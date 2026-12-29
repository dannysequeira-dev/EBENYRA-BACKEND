package com.ebenyra.pricingengine.dataaccess.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import com.ebenyra.pricingengine.domain.service.ports.output.message.PriceFacts;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The facts of S12, written in the transaction of what they state. A price is one aggregate per market and profile,
 * so that its version makes the natural key unique. The relay sends them on (ADR-028).
 */
public final class OutboxPriceFacts implements PriceFacts {

    private final OutboxWriter outbox;

    public OutboxPriceFacts(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void calculated(Scope scope, PriceBatch batch, List<UUID> generationMarkets) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("marketId", batch.marketId().toString());
        payload.put("profileId", batch.profileId().toString());
        payload.put("priceVersion", batch.version());
        payload.put("generationId", batch.generationId().toString());
        payload.put(
                "generationMarkets",
                generationMarkets.stream().map(UUID::toString).toList());
        payload.put("eventId", batch.eventId().toString());
        payload.put("eventRevision", batch.eventRevision());
        payload.put("marketRevision", batch.marketRevision());
        payload.put("policyVersion", batch.policyVersion());
        payload.put("validUntil", batch.validUntil().toString());
        outbox.append(
                scope,
                "PriceVersionPublished",
                "MarketPrice",
                DerivedId.of("market-price", scope.tenantId(), scope.bookId(), batch.profileId(), batch.marketId()),
                batch.version(),
                payload);
    }

    @Override
    public void rejected(Scope scope, UUID refusalId, UUID profileId, String commandKey, UUID marketId, String code) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("profileId", profileId.toString());
        payload.put("commandKey", commandKey);
        if (marketId != null) {
            payload.put("marketId", marketId.toString());
        }
        outbox.append(scope, "PricingRejected", "PriceRefusal", refusalId, 1, payload);
    }

    @Override
    public void policyChanged(Scope scope, long version) {
        outbox.append(
                scope,
                "PricingPolicyChanged",
                "PricingPolicy",
                DerivedId.of("pricing-policy", scope.tenantId(), scope.bookId()),
                version,
                Map.of("policyVersion", version));
    }
}
