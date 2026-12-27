package com.ebenyra.pricingengine.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import java.time.Duration;
import java.util.Set;

/**
 * The commercial controls of one policy version. All bounds are inclusive. They are synthetic controls of price
 * calculation and say nothing about stakes, payouts or exposure.
 *
 * @param margin the target overround: offered shares aim at one plus this
 * @param maxMove the largest change of the implied share of a selection against the price it replaces
 */
public record PricingPolicy(
        Rational margin,
        Rational minOverround,
        Rational maxOverround,
        Rational minFactor,
        Rational maxFactor,
        Rational maxMove,
        Rational maxReferenceOverround,
        Duration maxAge,
        Rational maxLine,
        Set<String> strategies,
        Rational maxCalibrationShift) {

    private static final Rational HALF = Rational.of(1, 2);
    /** A main price further from its model than this would shape the family more than the model does. */
    private static final Rational MAX_SHIFT = Rational.of(1, 4);

    /** A policy under which no family of lines is derived. */
    public PricingPolicy(
            Rational margin,
            Rational minOverround,
            Rational maxOverround,
            Rational minFactor,
            Rational maxFactor,
            Rational maxMove,
            Rational maxReferenceOverround,
            Duration maxAge,
            Rational maxLine,
            Set<String> strategies) {
        this(
                margin,
                minOverround,
                maxOverround,
                minFactor,
                maxFactor,
                maxMove,
                maxReferenceOverround,
                maxAge,
                maxLine,
                strategies,
                null);
    }

    public PricingPolicy {
        if (maxCalibrationShift != null
                && (maxCalibrationShift.signum() <= 0 || maxCalibrationShift.compareTo(MAX_SHIFT) > 0)) {
            throw invalid("The calibration shift is above 0 and at most 1/4");
        }
        strategies = Set.copyOf(strategies);
        if (strategies.isEmpty() || maxLine.signum() <= 0) {
            throw invalid("A policy states its strategies and its largest line");
        }
        if (margin.signum() < 0
                || minOverround.signum() < 0
                || minOverround.compareTo(margin) > 0
                || margin.compareTo(maxOverround) > 0
                || maxOverround.compareTo(HALF) > 0) {
            throw invalid("Overrounds satisfy 0 <= min <= target <= max <= 0.5");
        }
        if (minFactor.compareTo(Rational.ONE) <= 0 || minFactor.compareTo(maxFactor) >= 0) {
            throw invalid("Factors satisfy 1 < min < max");
        }
        if (maxMove.signum() <= 0 || maxMove.compareTo(Rational.ONE) > 0) {
            throw invalid("The largest move is above 0 and at most 1");
        }
        if (maxReferenceOverround.signum() < 0 || maxReferenceOverround.compareTo(Rational.ONE) > 0) {
            throw invalid("The reference overround is between 0 and 1");
        }
        if (maxAge.isNegative() || maxAge.isZero() || maxAge.compareTo(Duration.ofDays(1)) > 0) {
            throw invalid("The maximum age is above zero and at most one day");
        }
    }

    /** Refuses what the policy does not allow. The line is null for an unlined market. */
    public void requireAllowed(String strategy, String line) {
        if (!strategies.contains(strategy)) {
            throw Problem.conflict("STRATEGY_NOT_ALLOWED", "The policy does not allow this strategy");
        }
        if (line != null && Evaluator.line(line).abs().compareTo(maxLine) > 0) {
            throw Problem.conflict("LINE_LIMIT", "The line is outside the policy");
        }
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_POLICY", message);
    }
}
