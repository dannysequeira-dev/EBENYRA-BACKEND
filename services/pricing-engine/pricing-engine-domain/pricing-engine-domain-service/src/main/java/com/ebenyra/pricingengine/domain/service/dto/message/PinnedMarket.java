package com.ebenyra.pricingengine.domain.service.dto.message;

import java.util.List;
import java.util.UUID;

/** What the owner of a market definition states about it. */
public record PinnedMarket(
        UUID id,
        String state,
        int revision,
        UUID eventId,
        int eventRevision,
        String periodCode,
        UUID templateId,
        int templateRevision,
        List<Specifier> specifiers,
        List<Selection> selections) {

    public PinnedMarket {
        specifiers = List.copyOf(specifiers);
        selections = List.copyOf(selections);
    }

    public record Specifier(String name, String kind, String value) {}

    public record Selection(String key, String outcome, UUID participantId) {}
}
