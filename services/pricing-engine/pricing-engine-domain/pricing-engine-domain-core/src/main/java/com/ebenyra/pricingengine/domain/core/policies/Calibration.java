package com.ebenyra.pricingengine.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import com.ebenyra.pricingengine.domain.core.valueobjects.Score;
import java.math.BigInteger;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Moves a model's distribution to the main line of a market, so that the lines around it can be priced from the model's
 * shape and the main line's price.
 *
 * <p>Each scenario is weighted by {@code x^t}, where {@code t} is the statistic that the rule settles on: the total, or
 * the home margin. The share of the higher side at the main line rises strictly with {@code x}, so one {@code x} gives
 * the wanted share. It is sought as {@code n / 2^32} between a quarter and four, and the largest {@code n} whose share
 * does not exceed the target is taken. The arithmetic is exact; the root itself is approximated to one step of
 * {@code 2^-32}, always from below, which can move a price next to a ladder boundary by one step in favor of the
 * higher side.
 *
 * @param rule TOTAL or SPREAD
 * @param mainLine the total, or the handicap of the home side
 * @param target the fair effective share at the main line of OVER, or of HOME
 * @param exponent the {@code n} found, kept so that a calibration can be repeated
 * @param modelShare the share that the model gives before it is moved
 */
public record Calibration(
        PricingRule rule, Rational mainLine, Rational target, long exponent, Rational modelShare, List<Score> scores) {

    private static final int FRACTION_BITS = 32;
    private static final long ONE = 1L << FRACTION_BITS;
    private static final long LOWEST = ONE >> 2;
    private static final long HIGHEST = ONE << 2;
    /** Counts run from 0 to 200, so no total and no margin spreads further. It bounds the size of every power. */
    private static final int WIDEST_RANGE = 400;

    public Calibration {
        scores = List.copyOf(scores);
    }

    /**
     * @param maxShift how far the target may lie from the share the model gives by itself; further away the model and
     *     the main price disagree too much for either to shape the other
     */
    public static Calibration of(
            PricingRule rule, Rational mainLine, Rational target, Rational maxShift, List<Score> scores) {
        if (rule != PricingRule.TOTAL && rule != PricingRule.SPREAD) {
            throw Problem.invalid("UNSUPPORTED_RULE", "Only totals and spreads have a family of lines");
        }
        if (target.signum() <= 0 || target.compareTo(Rational.ONE) >= 0) {
            throw Problem.invalid("INVALID_NUMBER", "A share lies between zero and one");
        }
        requireQuarterSteps(mainLine);
        List<Score> collapsed = collapse(rule, scores);
        Rational modelShare = share(rule, mainLine, collapsed, ONE);
        if (modelShare.minus(target).abs().compareTo(maxShift) > 0) {
            throw refused("The main price is further from the model than the policy allows");
        }
        long low = LOWEST;
        long high = HIGHEST;
        if (share(rule, mainLine, collapsed, low).compareTo(target) > 0
                || share(rule, mainLine, collapsed, high).compareTo(target) < 0) {
            throw refused("No calibration within the bounds gives the main price");
        }
        if (share(rule, mainLine, collapsed, high).compareTo(target) == 0) {
            low = high;
        }
        while (high - low > 1) {
            long middle = low + (high - low) / 2;
            if (share(rule, mainLine, collapsed, middle).compareTo(target) <= 0) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return new Calibration(rule, mainLine, target, low, modelShare, collapsed);
    }

    /**
     * The calibrated share of one side at a line. At the main line it is the target itself. Elsewhere it is held on its
     * side of the target, so that what the last step of the search leaves over can never put a better handicap behind
     * the main line.
     */
    public Rational share(Role role, Rational line) {
        requireQuarterSteps(line);
        Role higher = higher(rule);
        Rational share;
        int direction = line.compareTo(mainLine);
        if (direction == 0) {
            share = target;
        } else {
            share = share(rule, line, scores, exponent);
            // A higher total is harder for OVER; a higher home handicap is easier for HOME.
            boolean easier = rule == PricingRule.TOTAL ? direction < 0 : direction > 0;
            if (easier ? share.compareTo(target) < 0 : share.compareTo(target) > 0) {
                share = target;
            }
        }
        if (role == higher) {
            return share;
        }
        if (role != (rule == PricingRule.TOTAL ? Role.UNDER : Role.AWAY)) {
            throw Problem.invalid("UNSUPPORTED_RULE", "The selection is not a side of the family");
        }
        return Rational.ONE.minus(share);
    }

    private static void requireQuarterSteps(Rational line) {
        if (line.times(Rational.of(4, 1)).denominator().bitLength() != 1) {
            throw Problem.invalid("UNSUPPORTED_RULE", "A line is a number in quarter steps");
        }
    }

    /** One entry for each total or margin, which is all that a line can tell apart. */
    private static List<Score> collapse(PricingRule rule, List<Score> scores) {
        SortedMap<Integer, Long> weights = new TreeMap<>();
        for (Score score : scores) {
            int statistic = rule == PricingRule.TOTAL ? score.home() + score.away() : score.home() - score.away();
            weights.merge(statistic, score.weight(), Math::addExact);
        }
        if (weights.isEmpty() || (long) weights.lastKey() - weights.firstKey() > WIDEST_RANGE) {
            throw Problem.invalid("UNSUPPORTED_RULE", "A distribution has outcomes within 400 of each other");
        }
        return weights.entrySet().stream()
                .map(entry -> new Score(Math.max(entry.getKey(), 0), Math.max(-entry.getKey(), 0), entry.getValue()))
                .toList();
    }

    private static Role higher(PricingRule rule) {
        return rule == PricingRule.TOTAL ? Role.OVER : Role.HOME;
    }

    /** The share of the higher side when every scenario is weighted by {@code (exponent / 2^32)^t}. */
    private static Rational share(PricingRule rule, Rational line, List<Score> scores, long exponent) {
        Function<Score, Integer> statistic =
                rule == PricingRule.TOTAL ? score -> score.home() + score.away() : score -> score.home() - score.away();
        int lowest = scores.stream().mapToInt(statistic::apply).min().orElseThrow();
        int highest = scores.stream().mapToInt(statistic::apply).max().orElseThrow();
        // x^(t - lowest) scaled by 2^(32 * (highest - lowest)) is a whole number for every t.
        int common = Math.min(Long.numberOfTrailingZeros(exponent), FRACTION_BITS);
        BigInteger base = BigInteger.valueOf(exponent >> common);
        BigInteger[] powers = new BigInteger[highest - lowest + 1];
        BigInteger power = BigInteger.ONE;
        for (int i = 0; i < powers.length; i++) {
            powers[i] = power.shiftLeft((FRACTION_BITS - common) * (powers.length - 1 - i));
            power = power.multiply(base);
        }
        return Evaluator.share(
                rule,
                higher(rule),
                line,
                scores,
                score -> powers[statistic.apply(score) - lowest].multiply(BigInteger.valueOf(score.weight())));
    }

    private static Problem refused(String message) {
        return Problem.conflict("CALIBRATION_REFUSED", message);
    }
}
