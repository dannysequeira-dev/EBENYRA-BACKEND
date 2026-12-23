package com.ebenyra.marketcatalog.domain.service.dto.command;

import java.util.List;
import java.util.UUID;

/** Selections are optional; with define, the market is made complete and DEFINED in the same transaction. */
public record CreateMarket(
        UUID eventId,
        UUID templateId,
        String periodCode,
        List<Specifier> specifiers,
        List<Selection> selections,
        boolean define) {

    public CreateMarket {
        specifiers = specifiers == null ? List.of() : List.copyOf(specifiers);
        selections = selections == null ? List.of() : List.copyOf(selections);
    }

    public record Specifier(String name, String value) {}

    public record Selection(String outcome, UUID participantId) {}
}
