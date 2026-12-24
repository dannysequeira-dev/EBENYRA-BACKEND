package com.ebenyra.marketcatalog.domain.core.valueobjects;

import java.util.List;
import java.util.UUID;

/**
 * Binds a type revision to the revision of one sport and to the periods, event types and statistics that it
 * supports. The settlement rule is a symbolic contract identity and version: nothing resolves or compiles it.
 */
public record TemplateBinding(
        UUID typeId,
        int typeRevision,
        UUID sportId,
        int sportRevision,
        List<String> periods,
        List<String> eventTypes,
        List<String> statistics,
        String ruleContractId,
        int ruleContractVersion) {
    public TemplateBinding {
        periods = periods == null ? List.of() : List.copyOf(periods);
        eventTypes = eventTypes == null ? List.of() : List.copyOf(eventTypes);
        statistics = statistics == null ? List.of() : List.copyOf(statistics);
    }
}
