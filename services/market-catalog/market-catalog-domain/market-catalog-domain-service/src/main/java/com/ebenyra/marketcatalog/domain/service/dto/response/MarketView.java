package com.ebenyra.marketcatalog.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/** A definition of a market and its selections. It carries no price and says nothing about an offer. */
public record MarketView(
        UUID id,
        UUID tenantId,
        String state,
        int revision,
        Reference event,
        Reference marketType,
        Reference template,
        Reference sport,
        String periodCode,
        List<Specifier> specifiers,
        String ruleContractId,
        int ruleContractVersion,
        boolean ruleResolvable,
        List<Selection> selections) {

    public MarketView {
        specifiers = List.copyOf(specifiers);
        selections = List.copyOf(selections);
    }

    public record Reference(UUID id, int revision) {}

    public record Specifier(String name, String kind, String value) {}

    public record Selection(String key, String outcome, UUID participantId) {}
}
