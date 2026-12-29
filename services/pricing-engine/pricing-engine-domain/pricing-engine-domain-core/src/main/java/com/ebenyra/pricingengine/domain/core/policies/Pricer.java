package com.ebenyra.pricingengine.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
import com.ebenyra.pricingengine.domain.core.valueobjects.Odds;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Quote;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a complete batch of prices for one market and refuses it as a whole when any price, after rounding, breaks
 * the policy.
 */
public final class Pricer {

    private Pricer() {}

    /** A selection and, for a model or a reference, the share it starts from. */
    public record Side(String key, Role role, Rational share) {}

    /** A selection and the price that a person or a source states for it. */
    public record Stated(String key, Role role, Odds price) {}

    /**
     * Applies the target margin proportionally to fair shares and rounds to the ladder.
     *
     * @param sides fair effective shares of all selections
     */
    public static List<Quote> fromShares(PricingRule rule, List<Side> sides, PricingPolicy policy, Ladder ladder) {
        requireComplete(
                rule,
                sides.stream().map(Side::role).toList(),
                sides.stream().map(Side::key).toList());
        return fromShares(rule, sides, Rational.ONE.plus(policy.margin()), policy, ladder);
    }

    /**
     * Prices a line of a calibrated family.
     *
     * @param overround what the implied shares of the family's main line add up to
     */
    public static List<Quote> derived(
            PricingRule rule, List<Side> sides, Rational overround, PricingPolicy policy, Ladder ladder) {
        requireComplete(
                rule,
                sides.stream().map(Side::role).toList(),
                sides.stream().map(Side::key).toList());
        if (overround.compareTo(Rational.ONE) < 0) {
            throw Problem.conflict("REFERENCE_REFUSED", "A main line without overround prices no family");
        }
        return fromShares(rule, sides, overround, policy, ladder);
    }

    private static List<Quote> fromShares(
            PricingRule rule, List<Side> sides, Rational target, PricingPolicy policy, Ladder ladder) {
        List<Quote> quotes = new ArrayList<>();
        for (Side side : sides) {
            Rational offered = side.share().times(target);
            if (offered.signum() <= 0 || offered.compareTo(Rational.ONE) >= 0) {
                throw Problem.conflict("NO_PRICE", "With the margin, a selection has no price above the stake");
            }
            Odds exact = new Odds(Rational.ONE.dividedBy(offered).minus(Rational.ONE));
            quotes.add(new Quote(side.key(), side.role(), ladder.snap(exact), evidence(side.share())));
        }
        return validated(rule, quotes, policy);
    }

    /**
     * Removes the overround of a complete reference batch in proportion and applies the local margin. The result is an
     * approximation from the reference and no proof of any probability.
     */
    public static List<Quote> fromReference(
            PricingRule rule, List<Stated> reference, PricingPolicy policy, Ladder ladder) {
        requireComplete(
                rule,
                reference.stream().map(Stated::role).toList(),
                reference.stream().map(Stated::key).toList());
        if (!rule.partition()) {
            throw Problem.conflict("REFERENCE_UNSUPPORTED", "Only an exclusive complete market is priced from others");
        }
        Rational sum =
                sum(reference.stream().map(side -> side.price().implied()).toList());
        Rational overround = sum.minus(Rational.ONE);
        if (overround.signum() < 0 || overround.compareTo(policy.maxReferenceOverround()) > 0) {
            throw Problem.conflict("REFERENCE_REFUSED", "The overround of the reference is outside the policy");
        }
        return fromShares(
                rule,
                reference.stream()
                        .map(side -> new Side(
                                side.key(), side.role(), side.price().implied().dividedBy(sum)))
                        .toList(),
                policy,
                ladder);
    }

    /** A calibrated share can have thousands of digits; what is kept beside a price is rounded, never the price. */
    private static Rational evidence(Rational share) {
        return share.denominator().bitLength() > 128 ? Rational.of(share.decimal(18, RoundingMode.DOWN)) : share;
    }

    /** A complete batch stated by a person: every price is a ladder step and the batch satisfies the policy. */
    public static List<Quote> manual(PricingRule rule, List<Stated> stated, PricingPolicy policy, Ladder ladder) {
        requireComplete(
                rule,
                stated.stream().map(Stated::role).toList(),
                stated.stream().map(Stated::key).toList());
        for (Stated side : stated) {
            if (!ladder.holds(side.price())) {
                throw Problem.conflict("OFF_LADDER", "A stated price is a step of the ladder");
            }
        }
        return validated(
                rule,
                stated.stream()
                        .map(side -> new Quote(side.key(), side.role(), side.price(), null))
                        .toList(),
                policy);
    }

    /** Refuses a current batch that the policy and ladder no longer allow. */
    public static void requireOffered(PricingRule rule, List<Quote> quotes, PricingPolicy policy, Ladder ladder) {
        if (quotes.stream().anyMatch(quote -> !ladder.holds(quote.price()))) {
            throw Problem.conflict("OFF_LADDER", "A price is no step of the ladder");
        }
        validated(rule, quotes, policy);
    }

    /**
     * Changes one side and derives the others. The remaining share of the target is split over the other selections in
     * proportion to the shares that their current prices imply, so that with two selections the other one takes all of
     * it. More than two selections need the explicit permission to redistribute.
     */
    public static List<Quote> oneSide(
            PricingRule rule,
            List<Quote> current,
            Stated change,
            boolean redistribute,
            PricingPolicy policy,
            Ladder ladder) {
        if (!rule.partition()) {
            throw Problem.conflict("ONE_SIDE_UNSUPPORTED", "Overlapping selections are repriced as a whole");
        }
        if (current.size() > 2 && !redistribute) {
            throw Problem.conflict("ONE_SIDE_UNSUPPORTED", "Three or more selections are repriced as a whole");
        }
        if (!ladder.holds(change.price())) {
            throw Problem.conflict("OFF_LADDER", "A stated price is a step of the ladder");
        }
        Map<String, Quote> others = new LinkedHashMap<>();
        current.forEach(quote -> others.put(quote.key(), quote));
        if (others.remove(change.key()) == null) {
            throw Problem.invalid("UNKNOWN_SELECTION", "The changed selection is not part of the current price");
        }
        Rational residual =
                Rational.ONE.plus(policy.margin()).minus(change.price().implied());
        Rational weight = sum(
                others.values().stream().map(quote -> quote.price().implied()).toList());
        List<Quote> quotes = new ArrayList<>();
        for (Quote quote : current) {
            if (quote.key().equals(change.key())) {
                quotes.add(new Quote(quote.key(), quote.role(), change.price(), null));
                continue;
            }
            Rational offered = residual.times(quote.price().implied()).dividedBy(weight);
            if (offered.signum() <= 0 || offered.compareTo(Rational.ONE) >= 0) {
                throw Problem.conflict("NO_PRICE", "The change leaves no price for the other side");
            }
            Odds exact = new Odds(Rational.ONE.dividedBy(offered).minus(Rational.ONE));
            quotes.add(new Quote(quote.key(), quote.role(), ladder.snap(exact), null));
        }
        return validated(rule, quotes, policy);
    }

    /** Refuses a batch that moves a selection further than the policy allows from the price it replaces. */
    public static void requireWithinMove(List<Quote> current, List<Quote> next, PricingPolicy policy) {
        Map<String, Quote> before = new LinkedHashMap<>();
        current.forEach(quote -> before.put(quote.key(), quote));
        for (Quote quote : next) {
            Quote previous = before.get(quote.key());
            if (previous != null
                    && quote.price()
                                    .implied()
                                    .minus(previous.price().implied())
                                    .abs()
                                    .compareTo(policy.maxMove())
                            > 0) {
                throw Problem.conflict("MOVE_LIMIT", "A selection moves further than the policy allows");
            }
        }
    }

    /** The overround of the offered prices; meaningful only for an exclusive complete market. */
    public static Rational overround(List<Quote> quotes) {
        return sum(quotes.stream().map(quote -> quote.price().implied()).toList())
                .minus(Rational.ONE);
    }

    /** The margin of the offered prices: their implied shares per winner of a result, minus one. */
    public static Rational margin(PricingRule rule, List<Quote> quotes) {
        return sum(quotes.stream().map(quote -> quote.price().implied()).toList())
                .dividedBy(Rational.of(rule.winnersPerResult(), 1))
                .minus(Rational.ONE);
    }

    private static List<Quote> validated(PricingRule rule, List<Quote> quotes, PricingPolicy policy) {
        for (Quote quote : quotes) {
            Rational factor = quote.price().factor();
            if (factor.compareTo(policy.minFactor()) < 0 || factor.compareTo(policy.maxFactor()) > 0) {
                throw Problem.conflict("PRICE_LIMIT", "A price is outside the allowed range");
            }
        }
        Rational margin = margin(rule, quotes);
        if (margin.compareTo(policy.minOverround()) < 0 || margin.compareTo(policy.maxOverround()) > 0) {
            throw Problem.conflict("MARGIN_LIMIT", "The overround of the batch is outside the policy");
        }
        return List.copyOf(quotes);
    }

    private static void requireComplete(PricingRule rule, List<Role> roles, List<String> keys) {
        if (!rule.accepts(roles) || keys.stream().distinct().count() != keys.size()) {
            throw Problem.invalid("INCOMPLETE_BATCH", "A batch holds every selection of its rule exactly once");
        }
    }

    private static Rational sum(List<Rational> values) {
        Rational total = Rational.ZERO;
        for (Rational value : values) {
            total = total.plus(value);
        }
        return total;
    }
}
