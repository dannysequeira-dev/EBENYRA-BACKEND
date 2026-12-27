package com.ebenyra.pricingengine.domain.service.services;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.entities.PriceVersion;
import com.ebenyra.pricingengine.domain.core.policies.Calibration;
import com.ebenyra.pricingengine.domain.core.policies.Evaluator;
import com.ebenyra.pricingengine.domain.core.policies.Pricer;
import com.ebenyra.pricingengine.domain.core.policies.PricingPolicy;
import com.ebenyra.pricingengine.domain.core.policies.SelectionRoles;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Quote;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import com.ebenyra.pricingengine.domain.core.valueobjects.Score;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.Strategy;
import com.ebenyra.pricingengine.domain.service.dto.message.ModelSnapshot;
import com.ebenyra.pricingengine.domain.service.dto.message.PinnedMarket;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The alternate lines of one main line: the model is moved to the main line's price and each line is priced from it. A
 * line that cannot be supported is refused by itself; the main line is not.
 */
final class FamilyLines {

    private FamilyLines() {}

    /**
     * @param main the main line as read
     * @param preview the price that the main line is about to get
     */
    static Calibration calibrate(
            PricingServiceImpl.Inputs main, PriceVersion preview, ModelSnapshot model, PricingPolicy policy) {
        if (policy.maxCalibrationShift() == null) {
            throw Problem.conflict("DERIVED_NOT_ALLOWED", "The policy states no calibration bound");
        }
        PricingRule rule = main.rule();
        if (rule != PricingRule.TOTAL && rule != PricingRule.SPREAD) {
            throw Problem.invalid("UNSUPPORTED_RULE", "Only totals and spreads have a family of lines");
        }
        Role higher = higher(rule);
        Map<String, Role> roles = roles(main.market(), rule, sides(main.market(), model, main.side()));
        Quote quote = preview.quotes().stream()
                .filter(candidate -> roles.get(candidate.key()) == higher)
                .findFirst()
                .orElseThrow(() -> Problem.invalid("UNSUPPORTED_RULE", "The main line has no such side"));
        Quote other = preview.quotes().stream()
                .filter(candidate -> !candidate.key().equals(quote.key()))
                .findFirst()
                .orElseThrow();
        // Only a price calculated here from shares has the current margin as its overround. Any other, a carried one
        // included, is read from the price itself, so that the main line is reproduced exactly.
        Rational target = fromShares(main)
                ? quote.fairShare()
                : quote.price()
                        .implied()
                        .dividedBy(quote.price().implied().plus(other.price().implied()));
        List<Score> scores = model.scores().stream()
                .map(score -> new Score(score.home(), score.away(), score.weight()))
                .toList();
        return Calibration.of(
                rule,
                homeLine(main.market(), rule, model, main.side(), main.line()),
                target,
                policy.maxCalibrationShift(),
                scores);
    }

    static Rational overround(PricingServiceImpl.Inputs main, PriceVersion preview, PricingPolicy policy) {
        return fromShares(main)
                ? Rational.ONE.plus(policy.margin())
                : preview.quotes().stream()
                        .map(quote -> quote.price().implied())
                        .reduce(Rational.ZERO, Rational::plus);
    }

    private static boolean fromShares(PricingServiceImpl.Inputs main) {
        Strategy strategy = main.request().strategy();
        return strategy == Strategy.MODEL || strategy == Strategy.REFERENCE;
    }

    /** The proposal of one derived line. */
    static PriceVersion.Proposal proposal(
            PricingServiceImpl.Inputs main,
            PricingServiceImpl.Inputs line,
            Calibration calibration,
            PriceVersion preview,
            PricingPolicy policy) {
        requireSameFamily(main.market(), line.market());
        ModelSnapshot model = line.model();
        Map<String, Role> roles = roles(line.market(), line.rule(), sides(line.market(), model, line.side()));
        Rational at = homeLine(line.market(), line.rule(), model, line.side(), line.line());
        List<Pricer.Side> priced = line.market().selections().stream()
                .map(selection -> new Pricer.Side(
                        selection.key(), roles.get(selection.key()), calibration.share(roles.get(selection.key()), at)))
                .toList();
        Instant notAfter =
                preview.validUntil().isBefore(model.validUntil()) ? preview.validUntil() : model.validUntil();
        return new PriceVersion.Proposal.Derived(
                priced,
                overround(main, preview, policy),
                notAfter,
                preview.referencedAt(),
                new PriceVersion.Basis(line.request().modelId(), line.request().modelVersion(), model.artifactHash()));
    }

    /**
     * Whether a better handicap ever pays more among the lines as rounded, the main line included. The mathematics
     * excludes it; this refuses the lines rather than publish them if it ever happened.
     */
    static boolean ordered(
            PricingRule rule, List<Map.Entry<Rational, PriceBatch>> family, Map<UUID, String> higherKey) {
        List<Map.Entry<Rational, PriceBatch>> lines = new ArrayList<>(family);
        lines.sort(Comparator.comparing(Map.Entry<Rational, PriceBatch>::getKey));
        Rational[] before = null;
        for (var line : lines) {
            String key = higherKey.get(line.getValue().marketId());
            Rational[] nets = new Rational[2];
            for (var selection : line.getValue().selections()) {
                nets[selection.key().equals(key) ? 0 : 1] = Rational.parse(selection.net());
            }
            // Up the lines, a home handicap gets easier and pays less; an over gets harder and pays more.
            if (before != null) {
                int higher = nets[0].compareTo(before[0]);
                int lower = nets[1].compareTo(before[1]);
                if (rule == PricingRule.SPREAD ? higher > 0 || lower < 0 : higher < 0 || lower > 0) {
                    return false;
                }
            }
            before = nets;
        }
        return true;
    }

    static String higherKey(PricingServiceImpl.Inputs input, ModelSnapshot model) {
        Map<String, Role> roles = roles(input.market(), input.rule(), sides(input.market(), model, input.side()));
        return roles.entrySet().stream()
                .filter(entry -> entry.getValue() == higher(input.rule()))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
    }

    /** The line as the evaluator takes it: the total, or the handicap of the home side. */
    static Rational homeLine(PinnedMarket market, PricingRule rule, ModelSnapshot model, UUID side, String line) {
        Rational stated = Evaluator.line(line);
        return rule == PricingRule.SPREAD && SelectionRoles.namesAway(sides(market, model, side))
                ? Rational.ZERO.minus(stated)
                : stated;
    }

    private static Role higher(PricingRule rule) {
        return rule == PricingRule.TOTAL ? Role.OVER : Role.HOME;
    }

    private static SelectionRoles.Sides sides(PinnedMarket market, ModelSnapshot model, UUID side) {
        return new SelectionRoles.Sides(model.homeParticipantId(), model.awayParticipantId(), side);
    }

    private static Map<String, Role> roles(PinnedMarket market, PricingRule rule, SelectionRoles.Sides sides) {
        return SelectionRoles.of(
                rule,
                market.selections().stream()
                        .map(selection -> new SelectionRoles.Member(
                                selection.key(), selection.outcome(), selection.participantId()))
                        .toList(),
                sides);
    }

    /** The lines of a family differ in their line and in nothing else. */
    private static void requireSameFamily(PinnedMarket main, PinnedMarket line) {
        if (!main.eventId().equals(line.eventId())
                || !main.templateId().equals(line.templateId())
                || main.templateRevision() != line.templateRevision()
                || !main.periodCode().equals(line.periodCode())
                || !others(main).equals(others(line))) {
            throw Problem.invalid("OTHER_FAMILY", "A derived market differs from its main line in the line only");
        }
    }

    private static Set<String> others(PinnedMarket market) {
        return market.specifiers().stream()
                .filter(specifier -> !"line".equals(specifier.name()))
                .map(specifier -> specifier.name() + "=" + specifier.value())
                .collect(Collectors.toSet());
    }
}
