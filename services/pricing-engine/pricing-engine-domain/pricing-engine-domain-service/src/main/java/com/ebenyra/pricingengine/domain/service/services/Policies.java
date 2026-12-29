package com.ebenyra.pricingengine.domain.service.services;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.policies.PricingPolicy;
import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.Strategy;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** A stored policy version as the domain reads it. */
final class Policies {

    private Policies() {}

    static PricingPolicy policy(PolicyView view) {
        if (view.maxAgeSeconds() == null) {
            throw Problem.invalid("INVALID_POLICY", "The maximum age is required");
        }
        return new PricingPolicy(
                Rational.parse(view.margin()),
                Rational.parse(view.minOverround()),
                Rational.parse(view.maxOverround()),
                Rational.parse(view.minFactor()),
                Rational.parse(view.maxFactor()),
                Rational.parse(view.maxMove()),
                Rational.parse(view.maxReferenceOverround()),
                Duration.ofSeconds(view.maxAgeSeconds()),
                Rational.parse(view.maxLine()),
                Set.copyOf(view.strategies()),
                view.maxCalibrationShift() == null ? null : Rational.parse(view.maxCalibrationShift()));
    }

    /** At least one known strategy, and a positive largest line. */
    static void requireScopeRules(PolicyView view) {
        if (!view.strategies().stream()
                .allMatch(name -> Arrays.stream(Strategy.values())
                        .anyMatch(strategy -> strategy.name().equals(name)))) {
            throw Problem.invalid("INVALID_POLICY", "A strategy is unknown");
        }
        Set<String> templates = new HashSet<>();
        if (view.markets().size() > 500
                || !view.markets().stream()
                        .allMatch(mapping -> mapping.templateId() != null
                                && templates.add(mapping.templateId() + "/" + mapping.templateRevision())
                                && Arrays.stream(PricingRule.values())
                                        .anyMatch(rule -> rule.name().equals(mapping.rule())))) {
            throw Problem.invalid("INVALID_POLICY", "Each template revision is registered once, with a known rule");
        }
    }

    static Ladder ladder(PolicyView view) {
        Ladder.Rounding rounding = switch (String.valueOf(view.rounding())) {
            case "DOWN" -> Ladder.Rounding.DOWN;
            case "NEAREST" -> Ladder.Rounding.NEAREST;
            default -> throw Problem.invalid("INVALID_POLICY", "The rounding is DOWN or NEAREST");
        };
        Ladder ladder = Ladder.synthetic(rounding);
        if (!ladder.version().equals(view.ladderVersion())) {
            throw Problem.invalid("INVALID_POLICY", "The only ladder is " + ladder.version());
        }
        return ladder;
    }
}
