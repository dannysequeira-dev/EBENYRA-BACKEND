package com.ebenyra.pricingengine.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.policies.Evaluator;
import com.ebenyra.pricingengine.domain.core.policies.Pricer;
import com.ebenyra.pricingengine.domain.core.policies.PricingPolicy;
import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Quote;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One immutable price of a market in a profile. The next version is only ever made from the current one, so that the
 * version step, the move limit and the expiry of what it derives from cannot be skipped.
 */
public record PriceVersion(
        long version, PricingRule rule, List<Quote> quotes, Instant validUntil, Basis basis, Instant referencedAt) {

    public PriceVersion {
        quotes = List.copyOf(quotes);
    }

    /** The model version that a price rests on, or null. */
    public record Basis(UUID modelId, int modelVersion, String artifactHash) {}

    /** What the next price is made from. */
    public sealed interface Proposal {

        record Modelled(List<Pricer.Side> sides, Basis basis, Instant modelValidUntil) implements Proposal {
            public Modelled {
                sides = List.copyOf(sides);
            }
        }

        /** @param quotedLine the line the reference was quoted for, null when unlined */
        record Reference(List<Pricer.Stated> stated, Instant quotedAt, String quotedLine) implements Proposal {
            public Reference {
                stated = List.copyOf(stated);
            }
        }

        record Manual(List<Pricer.Stated> stated) implements Proposal {
            public Manual {
                stated = List.copyOf(stated);
            }
        }

        record OneSide(Pricer.Stated change, boolean redistribute) implements Proposal {}

        /**
         * A line of a family, priced from shares calibrated to its main line.
         *
         * @param notAfter until when the main line that shaped it is valid
         * @param referencedAt the reference behind the main line, null when none is
         */
        record Derived(List<Pricer.Side> sides, Rational overround, Instant notAfter, Instant referencedAt, Basis basis)
                implements Proposal {
            public Derived {
                sides = List.copyOf(sides);
            }
        }

        /** The current price again in a new calculation. It is not renewed: it keeps its own expiry and origin. */
        record Carried() implements Proposal {}
    }

    /**
     * @param current the price in force, or null
     * @param expected the version that the caller saw, 0 when none
     * @param line the line of the market, or null
     */
    public static PriceVersion next(
            PriceVersion current,
            long expected,
            PricingRule rule,
            String line,
            Proposal proposal,
            PricingPolicy policy,
            Ladder ladder,
            Instant now) {
        if ((current == null ? 0 : current.version) != expected) {
            throw Problem.conflict("VERSION_CONFLICT", "The market has another price version");
        }
        Instant until = now.plus(policy.maxAge());
        Basis basis = null;
        // When the oldest reference quote behind this price was made, or null when none is.
        Instant referencedAt = null;
        List<Quote> quotes;
        switch (proposal) {
            case Proposal.Modelled modelled -> {
                quotes = Pricer.fromShares(rule, modelled.sides(), policy, ladder);
                until = earlier(until, modelled.modelValidUntil());
                basis = modelled.basis();
            }
            case Proposal.Reference reference -> {
                requireQuotedFor(line, reference.quotedLine());
                if (reference.quotedAt().isAfter(now)) {
                    throw Problem.conflict("REFERENCE_REFUSED", "A reference is not quoted in the future");
                }
                quotes = Pricer.fromReference(rule, reference.stated(), policy, ladder);
                until = earlier(until, reference.quotedAt().plus(policy.maxAge()));
                referencedAt = reference.quotedAt();
            }
            case Proposal.Manual manual -> quotes = Pricer.manual(rule, manual.stated(), policy, ladder);
            case Proposal.OneSide change -> {
                if (current == null) {
                    throw Problem.conflict("NO_CURRENT_PRICE", "There is no price to change");
                }
                if (!now.isBefore(current.validUntil) || current.rule != rule) {
                    throw Problem.conflict("STALE_PRICE", "The current price is expired or of another rule");
                }
                quotes = Pricer.oneSide(rule, current.quotes, change.change(), change.redistribute(), policy, ladder);
                // The other sides derive from the current price: the change neither outlives it nor loses its basis.
                until = earlier(until, current.validUntil);
                basis = current.basis;
                referencedAt = current.referencedAt;
            }
            case Proposal.Derived derived -> {
                quotes = Pricer.derived(rule, derived.sides(), derived.overround(), policy, ladder);
                until = earlier(until, derived.notAfter());
                basis = derived.basis();
                referencedAt = derived.referencedAt();
            }
            case Proposal.Carried carried -> {
                if (current == null) {
                    throw Problem.conflict("NO_CURRENT_PRICE", "There is no price to carry over");
                }
                if (!now.isBefore(current.validUntil) || current.rule != rule) {
                    throw Problem.conflict("STALE_PRICE", "The current price is expired or of another rule");
                }
                Pricer.requireOffered(rule, current.quotes, policy, ladder);
                quotes = current.quotes;
                until = earlier(until, current.validUntil);
                basis = current.basis;
                referencedAt = current.referencedAt;
            }
        }
        // A line that comes back after its price ran out has no price to move from.
        if (current != null && !(proposal instanceof Proposal.Derived && !now.isBefore(current.validUntil))) {
            Pricer.requireWithinMove(current.quotes, quotes, policy);
        }
        if (!now.isBefore(until)) {
            throw Problem.conflict("INPUTS_EXPIRED", "The inputs have expired");
        }
        return new PriceVersion(expected + 1, rule, quotes, until, basis, referencedAt);
    }

    private static void requireQuotedFor(String line, String quoted) {
        boolean same = line == null
                ? quoted == null
                : quoted != null && sameLine(Evaluator.line(line), Evaluator.line(quoted));
        if (!same) {
            throw Problem.conflict("REFERENCE_REFUSED", "The reference was quoted for another line");
        }
    }

    private static boolean sameLine(Rational one, Rational other) {
        return one.equals(other);
    }

    private static Instant earlier(Instant one, Instant other) {
        return other.isBefore(one) ? other : one;
    }
}
