package com.ebenyra.marketcatalog.domain.service.dto.message;

import java.util.List;
import java.util.UUID;

/** A sport revision as the catalog states it. */
public record SportSnapshot(
        UUID id,
        boolean archived,
        int activeRevision,
        int revision,
        String state,
        List<Period> periods,
        List<Measure> eventTypes,
        List<Measure> statistics) {

    public SportSnapshot {
        periods = List.copyOf(periods);
        eventTypes = List.copyOf(eventTypes);
        statistics = List.copyOf(statistics);
    }

    public record Period(String code, String parent, String clock) {}

    public record Measure(String code, List<String> periods, String subject, String unit) {
        public Measure {
            periods = List.copyOf(periods);
        }
    }
}
