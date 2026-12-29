package com.ebenyra.pricingengine.domain.core.entities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.pricingengine.domain.core.policies.MarketCoverage;
import com.ebenyra.pricingengine.domain.core.policies.Pricer;
import com.ebenyra.pricingengine.domain.core.policies.PricingPolicy;
import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
import com.ebenyra.pricingengine.domain.core.valueobjects.Odds;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PriceVersionTest {

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
    private final Ladder ladder = Ladder.synthetic(Ladder.Rounding.DOWN);
    private final PricingPolicy policy = new PricingPolicy(
            Rational.of(5, 100),
            Rational.ZERO,
            Rational.of(20, 100),
            Rational.of(101, 100),
            Rational.of(101, 1),
            Rational.of(10, 100),
            Rational.of(15, 100),
            Duration.ofMinutes(5),
            Rational.of(100, 1),
            Set.of("MANUAL"));

    private static List<Pricer.Stated> both(String home, String away) {
        return List.of(
                new Pricer.Stated("h", Role.HOME, Odds.american(home)),
                new Pricer.Stated("a", Role.AWAY, Odds.american(away)));
    }

    private PriceVersion next(PriceVersion current, long expected, PriceVersion.Proposal proposal, Instant now) {
        return PriceVersion.next(current, expected, PricingRule.DRAW_NO_BET, null, proposal, policy, ladder, now);
    }

    @Test
    void theNextVersionKeepsTheStepTheMoveLimitAndTheExpiryOfItsBasis() {
        PriceVersion first = next(null, 0, new PriceVersion.Proposal.Manual(both("-110", "-110")), NOW);
        var change = new PriceVersion.Proposal.OneSide(new Pricer.Stated("h", Role.HOME, Odds.american("-130")), false);

        PriceVersion second = next(first, 1, change, NOW.plusSeconds(240));

        assertThat(second.version()).isEqualTo(2);
        assertThat(second.validUntil()).isEqualTo(first.validUntil());
        assertThatThrownBy(() -> next(first, 0, change, NOW)).hasMessageContaining("another price version");
        assertThatThrownBy(() -> next(first, 1, change, first.validUntil())).hasMessageContaining("expired");
        assertThatThrownBy(() -> next(first, 1, new PriceVersion.Proposal.Manual(both("+200", "-270")), NOW))
                .hasMessageContaining("further");
    }

    @Test
    void aReferenceAgesFromItsQuoteAndIsForTheSameLine() {
        var old = new PriceVersion.Proposal.Reference(both("-110", "-110"), NOW.minusSeconds(200), null);
        assertThat(next(null, 0, old, NOW).validUntil()).isEqualTo(NOW.plusSeconds(100));
        assertThatThrownBy(() -> next(null, 0, old, NOW.plusSeconds(100))).hasMessageContaining("expired");
        assertThatThrownBy(() -> next(
                        null,
                        0,
                        new PriceVersion.Proposal.Reference(both("-110", "-110"), NOW.plusSeconds(1), null),
                        NOW))
                .hasMessageContaining("future");
        assertThatThrownBy(
                        () -> next(null, 0, new PriceVersion.Proposal.Reference(both("-110", "-110"), NOW, "2.5"), NOW))
                .hasMessageContaining("another line");
    }

    @Test
    void aLineBelongsToALinedRuleAndOnlyToIt() {
        var line = new MarketCoverage.Condition("line", "DECIMAL", "-1.5");
        for (PricingRule rule : List.of(PricingRule.THREE_WAY, PricingRule.DRAW_NO_BET, PricingRule.DOUBLE_CHANCE)) {
            assertThatThrownBy(() -> MarketCoverage.terms(rule, List.of(line))).hasMessageContaining("line");
        }
        assertThatThrownBy(() -> MarketCoverage.terms(PricingRule.TOTAL, List.of()))
                .hasMessageContaining("line");
        assertThatThrownBy(() -> MarketCoverage.requireModelled(
                        List.of(new MarketCoverage.Condition("statistic", "STATISTIC", "CORNERS")), "GOALS"))
                .hasMessageContaining("does not cover");
    }

    @Test
    void aOneSideChangeKeepsTheReferenceItRestsOnAndATypedPriceDropsIt() {
        var quoted = new PriceVersion.Proposal.Reference(both("-110", "-110"), NOW.minusSeconds(5), null);
        PriceVersion referenced = next(null, 0, quoted, NOW);
        var change = new PriceVersion.Proposal.OneSide(new Pricer.Stated("h", Role.HOME, Odds.american("-115")), false);
        PriceVersion derived = next(referenced, 1, change, NOW);

        assertThat(derived.referencedAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(next(derived, 2, new PriceVersion.Proposal.Manual(both("-110", "-110")), NOW)
                        .referencedAt())
                .isNull();
    }
}
