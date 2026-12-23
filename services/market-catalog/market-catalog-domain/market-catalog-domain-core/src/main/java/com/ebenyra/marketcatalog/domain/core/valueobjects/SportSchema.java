package com.ebenyra.marketcatalog.domain.core.valueobjects;

import java.util.Map;
import java.util.Set;

/**
 * What of a sport revision a market depends on: for each period whether it runs on an elapsed clock, and for each
 * event type and statistic the periods it is allowed in (none listed means the whole contest) and its unit.
 */
public record SportSchema(
        Map<String, Boolean> elapsedByPeriod, Map<String, Measure> eventTypes, Map<String, Measure> statistics) {
    public SportSchema {
        elapsedByPeriod = Map.copyOf(elapsedByPeriod);
        eventTypes = Map.copyOf(eventTypes);
        statistics = Map.copyOf(statistics);
    }

    public record Measure(Set<String> periods, String unit) {
        public Measure {
            periods = Set.copyOf(periods);
        }

        public boolean allows(String period) {
            return periods.isEmpty() || periods.contains(period);
        }
    }
}
