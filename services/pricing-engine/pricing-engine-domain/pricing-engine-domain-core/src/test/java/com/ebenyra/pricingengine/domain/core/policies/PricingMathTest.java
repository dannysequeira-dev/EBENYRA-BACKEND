package com.ebenyra.pricingengine.domain.core.policies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
import com.ebenyra.pricingengine.domain.core.valueobjects.Odds;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Quote;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import com.ebenyra.pricingengine.domain.core.valueobjects.Score;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Golden values of the pricing contract, reproduced by hand, and properties over seeded distributions. */
class PricingMathTest {

    private static final Rational HALF = Rational.of(1, 2);
    private final Ladder nearest = Ladder.synthetic(Ladder.Rounding.NEAREST);
    private final Ladder down = Ladder.synthetic(Ladder.Rounding.DOWN);

    private static PricingPolicy policy(long marginPercent) {
        return new PricingPolicy(
                Rational.of(marginPercent, 100),
                Rational.ZERO,
                Rational.of(20, 100),
                Rational.of(101, 100),
                Rational.of(101, 1),
                Rational.of(1, 1),
                Rational.of(15, 100),
                Duration.ofMinutes(5),
                Rational.of(100, 1),
                java.util.Set.of("MANUAL"));
    }

    private static Pricer.Stated stated(String key, Role role, String american) {
        return new Pricer.Stated(key, role, Odds.american(american));
    }

    @Test
    void americanDecimalAndExactFormsAreOnePrice() {
        assertThat(Odds.american("+100")).isEqualTo(Odds.american("-100"));
        assertThat(Odds.american("-100").americanText()).isEqualTo("+100");
        assertThat(Odds.american("-110").net()).isEqualTo(Rational.of(10, 11));
        assertThat(Odds.american("-110").factor()).isEqualTo(Rational.of(21, 11));
        assertThat(Odds.american("+150")).isEqualTo(Odds.decimal("2.5"));
        assertThat(Odds.decimal("2.50").decimalText()).isEqualTo("2.5000");
        for (String invalid : new String[] {null, "", "99", "-99", "0", "+1.5", "1e3", "NaN", "+10000000"}) {
            assertThatThrownBy(() -> Odds.american(invalid)).hasMessageContaining("American");
        }
        assertThatThrownBy(() -> Odds.decimal("1")).hasMessageContaining("more than the stake");
        assertThatThrownBy(() -> Odds.decimal("2e5")).hasMessageContaining("Decimal");
        for (Odds step : down.steps()) {
            assertThat(Odds.american(step.americanText())).isEqualTo(step);
        }
    }

    @Test
    void theLadderRoundsDownOrToTheNearerStepAndNeverClamps() {
        Odds between = new Odds(Rational.of(19, 21));
        assertThat(down.snap(between).americanText()).isEqualTo("-111");
        assertThat(nearest.snap(between).americanText()).isEqualTo("-111");
        assertThat(down.snap(new Odds(Rational.of(1_999, 1_000))).americanText())
                .isEqualTo("+199");
        assertThat(nearest.snap(new Odds(Rational.of(1_999, 1_000))).americanText())
                .isEqualTo("+200");
        // Exactly between two steps, the lower one.
        assertThat(nearest.snap(new Odds(Rational.of(405, 200))).americanText()).isEqualTo("+200");
        assertThatThrownBy(() -> down.snap(new Odds(Rational.of(101, 1)))).hasMessageContaining("outside");
        assertThatThrownBy(() -> down.snap(new Odds(Rational.of(1, 101)))).hasMessageContaining("outside");
    }

    @Test
    void anEvenTwoWayMarketWithFivePercentIsMinusOneElevenAndMinusOneTenHasOneTwentyFirst() {
        List<Quote> priced = Pricer.fromShares(
                PricingRule.DRAW_NO_BET,
                List.of(new Pricer.Side("h", Role.HOME, HALF), new Pricer.Side("a", Role.AWAY, HALF)),
                policy(5),
                down);
        assertThat(priced).extracting(quote -> quote.price().americanText()).containsExactly("-111", "-111");

        List<Quote> manual = Pricer.manual(
                PricingRule.DRAW_NO_BET,
                List.of(stated("h", Role.HOME, "-110"), stated("a", Role.AWAY, "-110")),
                policy(5),
                down);
        assertThat(Pricer.overround(manual)).isEqualTo(Rational.of(1, 21));
    }

    @Test
    void anOverroundExactlyOnALimitIsAllowedAndOneJustBeyondItIsRefused() {
        var even = List.of(stated("h", Role.HOME, "-110"), stated("a", Role.AWAY, "-110"));
        // Two times -110 is an overround of exactly 1/21.
        for (var allowed : List.of(
                banded(Rational.of(4, 100), Rational.ZERO, Rational.of(1, 21)),
                banded(Rational.of(5, 100), Rational.of(1, 21), Rational.of(20, 100)))) {
            assertThat(Pricer.manual(PricingRule.DRAW_NO_BET, even, allowed, down))
                    .hasSize(2);
        }
        for (var refused : List.of(
                banded(Rational.of(4, 100), Rational.ZERO, Rational.of(1_000, 21_001)),
                banded(Rational.of(5, 100), Rational.of(1_000, 20_999), Rational.of(20, 100)))) {
            assertThatThrownBy(() -> Pricer.manual(PricingRule.DRAW_NO_BET, even, refused, down))
                    .hasMessageContaining("overround");
        }
    }

    @Test
    void aThreeWayMarketKeepsItsMarginAfterRounding() {
        List<Quote> priced = Pricer.fromShares(
                PricingRule.THREE_WAY,
                List.of(
                        new Pricer.Side("h", Role.HOME, Rational.of(45, 100)),
                        new Pricer.Side("d", Role.DRAW, Rational.of(30, 100)),
                        new Pricer.Side("a", Role.AWAY, Rational.of(25, 100))),
                policy(5),
                down);
        // Returns before the ladder of 1.1164, 2.1746 and 2.8095 for each unit staked, each rounded down.
        assertThat(priced).extracting(quote -> quote.price().americanText()).containsExactly("+111", "+215", "+280");
        assertThat(Pricer.overround(priced).compareTo(Rational.of(5, 100))).isGreaterThanOrEqualTo(0);
        assertThat(Pricer.overround(priced).compareTo(Rational.of(20, 100))).isLessThanOrEqualTo(0);
    }

    private static PricingPolicy banded(Rational margin, Rational lowest, Rational highest) {
        return new PricingPolicy(
                margin,
                lowest,
                highest,
                Rational.of(101, 100),
                Rational.of(101, 1),
                Rational.of(1, 1),
                Rational.of(15, 100),
                Duration.ofMinutes(5),
                Rational.of(100, 1),
                java.util.Set.of("MANUAL"));
    }

    @Test
    void aPushCountsForNeitherSideAndAQuarterLineIsTwoHalves() {
        // 40 percent over, 40 percent under, 20 percent exactly on the line.
        List<Score> push = List.of(new Score(3, 0, 4), new Score(1, 0, 4), new Score(2, 0, 2));
        assertThat(Evaluator.share(PricingRule.TOTAL, Role.OVER, Evaluator.line("2"), push))
                .isEqualTo(HALF);

        // Total 2.25 is half on 2.0 and half on 2.5: full wins 3 of 10, half wins 0, half losses 2 of 10.
        List<Score> quarter = List.of(new Score(3, 0, 3), new Score(2, 0, 2), new Score(0, 0, 5));
        assertThat(Evaluator.share(PricingRule.TOTAL, Role.OVER, Evaluator.line("2.25"), quarter))
                .isEqualTo(Rational.of(3, 9));
        assertThat(Evaluator.share(PricingRule.TOTAL, Role.UNDER, Evaluator.line("2.25"), quarter))
                .isEqualTo(Rational.of(6, 9));
    }

    @Test
    void theSameDistributionGivesConsistentDerivativesForRandomDistributions() {
        Random random = new Random(20_261_224L);
        for (int round = 0; round < 200; round++) {
            List<Score> scores = new ArrayList<>();
            for (int home = 0; home < 6; home++) {
                for (int away = 0; away < 6; away++) {
                    scores.add(new Score(home, away, 1 + random.nextInt(1_000)));
                }
            }
            Rational previous = Rational.ONE;
            for (String total : new String[] {"1.5", "2", "2.25", "2.5", "2.75", "3", "3.5"}) {
                Rational over = Evaluator.share(PricingRule.TOTAL, Role.OVER, Evaluator.line(total), scores);
                Rational under = Evaluator.share(PricingRule.TOTAL, Role.UNDER, Evaluator.line(total), scores);
                assertThat(over.plus(under)).isEqualTo(Rational.ONE);
                // A higher line is never easier to beat.
                assertThat(over.compareTo(previous)).isLessThanOrEqualTo(0);
                previous = over;
            }
            for (String line : new String[] {"-1.5", "-1", "-0.75", "0", "0.25", "1.5"}) {
                assertThat(Evaluator.share(PricingRule.SPREAD, Role.HOME, Evaluator.line(line), scores)
                                .plus(Evaluator.share(PricingRule.SPREAD, Role.AWAY, Evaluator.line(line), scores)))
                        .isEqualTo(Rational.ONE);
            }
            Rational home = Evaluator.share(PricingRule.THREE_WAY, Role.HOME, null, scores);
            Rational draw = Evaluator.share(PricingRule.THREE_WAY, Role.DRAW, null, scores);
            Rational away = Evaluator.share(PricingRule.THREE_WAY, Role.AWAY, null, scores);
            assertThat(home.plus(draw).plus(away)).isEqualTo(Rational.ONE);
            assertThat(Evaluator.share(PricingRule.DOUBLE_CHANCE, Role.HOME_OR_DRAW, null, scores))
                    .isEqualTo(home.plus(draw));
            assertThat(Evaluator.share(PricingRule.DRAW_NO_BET, Role.HOME, null, scores))
                    .isEqualTo(home.dividedBy(home.plus(away)));
        }
    }

    @Test
    void oneSideKeepsTheTargetAndRefusesWhatItCannotSplit() {
        List<Quote> current = Pricer.manual(
                PricingRule.DRAW_NO_BET,
                List.of(stated("h", Role.HOME, "-110"), stated("a", Role.AWAY, "-110")),
                policy(5),
                down);

        List<Quote> moved = Pricer.oneSide(
                PricingRule.DRAW_NO_BET, current, stated("h", Role.HOME, "-130"), false, policy(5), nearest);

        // 1.05 - 130/230 = 0.48478..., so the other side is priced at about +106.
        assertThat(moved).extracting(quote -> quote.price().americanText()).containsExactly("-130", "+106");
        assertThatThrownBy(() -> Pricer.oneSide(
                        PricingRule.THREE_WAY,
                        List.of(current.get(0), current.get(1), current.get(1)),
                        stated("h", Role.HOME, "-130"),
                        false,
                        policy(5),
                        nearest))
                .hasMessageContaining("as a whole");
        assertThatThrownBy(() -> Pricer.requireWithinMove(
                        current,
                        moved,
                        new PricingPolicy(
                                Rational.of(5, 100),
                                Rational.ZERO,
                                Rational.of(20, 100),
                                Rational.of(101, 100),
                                Rational.of(101, 1),
                                Rational.of(1, 100),
                                Rational.ZERO,
                                Duration.ofMinutes(1),
                                Rational.of(100, 1),
                                java.util.Set.of("MANUAL"))))
                .hasMessageContaining("further");
    }

    @Test
    void aReferenceLosesItsOwnMarginAndARoundedBatchOutsideTheBandIsRefused() {
        List<Quote> priced = Pricer.fromReference(
                PricingRule.DRAW_NO_BET,
                List.of(stated("h", Role.HOME, "-120"), stated("a", Role.AWAY, "-120")),
                policy(5),
                down);
        assertThat(priced).extracting(quote -> quote.price().americanText()).containsExactly("-111", "-111");
        assertThatThrownBy(() -> Pricer.fromReference(
                        PricingRule.DRAW_NO_BET,
                        List.of(stated("h", Role.HOME, "-200"), stated("a", Role.AWAY, "-200")),
                        policy(5),
                        down))
                .hasMessageContaining("overround of the reference");
        assertThatThrownBy(() -> Pricer.manual(
                        PricingRule.DRAW_NO_BET,
                        List.of(stated("h", Role.HOME, "+120"), stated("a", Role.AWAY, "+120")),
                        policy(5),
                        down))
                .hasMessageContaining("overround of the batch");
        assertThatThrownBy(() -> Pricer.manual(
                        PricingRule.DRAW_NO_BET, List.of(stated("h", Role.HOME, "-110")), policy(5), down))
                .hasMessageContaining("every selection");
    }

    @Test
    void overlappingOutcomesKeepTheMarginAndUnsignedOddsAreRefused() {
        // Three times +200 pays six for three staked, whatever happens.
        assertThatThrownBy(() -> Pricer.manual(
                        PricingRule.DOUBLE_CHANCE,
                        List.of(
                                stated("hd", Role.HOME_OR_DRAW, "+200"),
                                stated("ha", Role.HOME_OR_AWAY, "+200"),
                                stated("da", Role.DRAW_OR_AWAY, "+200")),
                        policy(5),
                        down))
                .hasMessageContaining("overround");
        assertThatThrownBy(() -> Odds.american("110")).hasMessageContaining("American");
    }

    @Test
    void rolesComeFromTheDefinitionAndTheNamedSideOwnsItsLine() {
        java.util.UUID home = java.util.UUID.randomUUID();
        java.util.UUID away = java.util.UUID.randomUUID();
        var cover = List.of(
                new SelectionRoles.Member("c", "COVER", null), new SelectionRoles.Member("n", "NOT_COVER", null));
        var named = new SelectionRoles.Sides(home, away, away);

        assertThat(SelectionRoles.of(PricingRule.SPREAD, cover, named))
                .containsEntry("c", Role.AWAY)
                .containsEntry("n", Role.HOME);
        assertThat(SelectionRoles.namesAway(named)).isTrue();
        assertThatThrownBy(
                        () -> SelectionRoles.of(PricingRule.SPREAD, cover, new SelectionRoles.Sides(home, away, null)))
                .hasMessageContaining("whose line");
        assertThatThrownBy(() -> SelectionRoles.of(
                        PricingRule.TOTAL,
                        List.of(
                                new SelectionRoles.Member("o", "OVER", null),
                                new SelectionRoles.Member("u", "UNDER", null)),
                        named))
                .hasMessageContaining("one side");
        assertThatThrownBy(() -> SelectionRoles.of(
                        PricingRule.MANUAL_PARTITION,
                        List.of(new SelectionRoles.Member("x", "HOME_OR_DRAW", null)),
                        new SelectionRoles.Sides(null, null, null)))
                .hasMessageContaining("partition");
    }
}
