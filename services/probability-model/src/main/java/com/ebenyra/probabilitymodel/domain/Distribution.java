package com.ebenyra.probabilitymodel.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A finite, exact joint distribution of two non-negative counts. The probability of a scenario is its weight divided
 * by the denominator, and the weights add up to the denominator: no mass is missing and none is implied. The
 * scenarios are kept in one order, so that equal distributions are equal values with one hash.
 */
public record Distribution(long denominator, List<Scenario> scenarios) {

    /** Bounds of the synthetic model; all are refused, never clamped. */
    public static final int MAX_SCENARIOS = 2_500;

    public static final int MAX_COUNT = 200;
    public static final long MAX_DENOMINATOR = 1_000_000_000_000_000L;

    public Distribution {
        if (denominator < 1 || denominator > MAX_DENOMINATOR) {
            throw invalid("The denominator is between 1 and " + MAX_DENOMINATOR);
        }
        if (scenarios == null || scenarios.isEmpty() || scenarios.size() > MAX_SCENARIOS) {
            throw invalid("Between 1 and " + MAX_SCENARIOS + " scenarios are required");
        }
        List<Scenario> ordered = new ArrayList<>(scenarios.size());
        Set<Integer> seen = new HashSet<>();
        long total = 0;
        for (Scenario scenario : scenarios) {
            if (scenario == null
                    || scenario.home() < 0
                    || scenario.home() > MAX_COUNT
                    || scenario.away() < 0
                    || scenario.away() > MAX_COUNT) {
                throw invalid("A count is between 0 and " + MAX_COUNT);
            }
            // Each weight is bounded by what is still unassigned, so the sum cannot overflow.
            if (scenario.weight() < 1 || scenario.weight() > denominator - total) {
                throw invalid("Weights are positive and add up to the denominator");
            }
            if (!seen.add(scenario.home() * (MAX_COUNT + 1) + scenario.away())) {
                throw invalid("A joint outcome is stated once");
            }
            total += scenario.weight();
            ordered.add(scenario);
        }
        if (total != denominator) {
            throw invalid("Weights are positive and add up to the denominator");
        }
        ordered.sort(Comparator.comparingInt(Scenario::home).thenComparingInt(Scenario::away));
        scenarios = List.copyOf(ordered);
    }

    /** The content hash of the distribution under one coverage. */
    public String hash(Coverage coverage) {
        StringBuilder text = new StringBuilder();
        for (Scenario scenario : scenarios) {
            text.append(scenario.home())
                    .append(',')
                    .append(scenario.away())
                    .append(',')
                    .append(scenario.weight())
                    .append(';');
        }
        return RequestHash.of(
                coverage.sportId(),
                coverage.eventId(),
                coverage.eventRevision(),
                coverage.periodCode(),
                coverage.statisticCode(),
                coverage.homeParticipantId(),
                coverage.awayParticipantId(),
                coverage.validUntil(),
                denominator,
                text);
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_DISTRIBUTION", message);
    }
}
