package com.ebenyra.pricingengine.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import java.util.List;
import java.util.UUID;

/** Whether a rule, and a model, describe every condition of a market. An unknown condition is never ignored. */
public final class MarketCoverage {

    /** A typed condition of the market definition. */
    public record Condition(String name, String kind, String value) {}

    /**
     * @param line the line of the market, or null
     * @param side the side that the market names, or null
     */
    public record Terms(String line, UUID side) {}

    private MarketCoverage() {}

    public static Terms terms(PricingRule rule, List<Condition> conditions) {
        String line = null;
        UUID side = null;
        for (Condition condition : conditions) {
            if (isLine(condition)) {
                line = condition.value();
            } else if ("SIDE".equals(condition.kind())) {
                side = UUID.fromString(condition.value());
            } else if (rule != PricingRule.MANUAL_PARTITION && "DECIMAL".equals(condition.kind())) {
                throw uncovered("The rule does not know " + condition.name());
            }
        }
        if (rule != PricingRule.MANUAL_PARTITION && rule.lined() != (line != null)) {
            throw Problem.conflict("UNSUPPORTED_RULE", "A total and a spread have a line, and no other rule does");
        }
        return new Terms(line, side);
    }

    /** A model of one counted statistic describes a line, a named side and that statistic, and nothing else. */
    public static void requireModelled(List<Condition> conditions, String statistic) {
        if (statistic == null) {
            throw uncovered("The policy registers no counted statistic for this template");
        }
        for (Condition condition : conditions) {
            boolean counted =
                    "STATISTIC".equals(condition.kind()) && condition.value().equals(statistic);
            if (!isLine(condition) && !counted && !"SIDE".equals(condition.kind())) {
                throw uncovered("The model does not cover " + condition.name());
            }
        }
    }

    private static boolean isLine(Condition condition) {
        return "line".equals(condition.name()) && "DECIMAL".equals(condition.kind());
    }

    private static Problem uncovered(String message) {
        return Problem.conflict("COVERAGE_MISMATCH", message);
    }
}
