package com.ebenyra.pricingengine.domain.core.policies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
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

/** Golden families derived by hand, and properties of the order of their prices over seeded distributions. */
class CalibrationTest {

    /** Home margins -1, 0, 1 and 2 with equal weights: at a main line of -0.5 the odds of home are x squared. */
    private static final List<Score> MARGINS =
            List.of(new Score(0, 1, 1), new Score(0, 0, 1), new Score(1, 0, 1), new Score(2, 0, 1));

    /** Totals 1, 2, 3 and 4 with equal weights. */
    private static final List<Score> TOTALS =
            List.of(new Score(1, 0, 1), new Score(2, 0, 1), new Score(3, 0, 1), new Score(4, 0, 1));

    private static final Rational MAIN_SPREAD = Rational.of(-1, 2);
    private static final Rational QUARTER = Rational.of(1, 4);
    private final Ladder down = Ladder.synthetic(Ladder.Rounding.DOWN);

    private static final PricingPolicy POLICY = new PricingPolicy(
            Rational.of(1, 20),
            Rational.ZERO,
            Rational.of(20, 100),
            Rational.of(101, 100),
            Rational.of(101, 1),
            Rational.ONE,
            Rational.of(15, 100),
            Duration.ofMinutes(5),
            Rational.of(100, 1),
            java.util.Set.of("MANUAL"));

    @Test
    void aMainLineAtEvenMoneyLeavesAnAgreeingModelAsItIs() {
        var calibration =
                Calibration.of(PricingRule.SPREAD, MAIN_SPREAD, Rational.of(1, 2), Rational.of(1, 10), MARGINS);

        assertThat(calibration.exponent()).isEqualTo(1L << 32);
        // Main -110/-110: the implied shares add up to 22/21.
        assertThat(family(calibration, Rational.of(22, 21)))
                .containsExactly(
                        "-300 +230", "-235 +186", "-150 +122", "-110 -110", "+122 -150", "+186 -235", "+230 -300");
    }

    @Test
    void newOddsOnTheMainLineMoveEveryDerivedPrice() {
        // Main -300/+200: implied 3/4 and 1/3, so the home share is 9/13 and x is exactly 3/2.
        var calibration =
                Calibration.of(PricingRule.SPREAD, MAIN_SPREAD, Rational.of(9, 13), Rational.of(1, 5), MARGINS);

        assertThat(calibration.exponent()).isEqualTo(3L << 31);
        assertThat(calibration.share(Role.HOME, Rational.of(1, 4))).isEqualTo(Rational.of(51, 59));
        assertThat(calibration.share(Role.HOME, Rational.of(-5, 4))).isEqualTo(Rational.of(27, 56));
        assertThat(family(calibration, Rational.of(13, 12)))
                .containsExactly(
                        "-1475 +580", "-1150 +510", "-480 +285", "-300 +200", "-230 +158", "-165 +116", "-110 -128");
    }

    @Test
    void aTotalFamilyFollowsTheSameRule() {
        var calibration =
                Calibration.of(PricingRule.TOTAL, Rational.of(5, 2), Rational.of(9, 13), Rational.of(1, 5), TOTALS);

        assertThat(calibration.exponent()).isEqualTo(3L << 31);
        assertThat(total(calibration, Rational.of(3, 2), Rational.of(13, 12))).isEqualTo("-1900 +650");
        assertThat(total(calibration, Rational.of(7, 2), Rational.of(13, 12))).isEqualTo("+122 -173");
    }

    @Test
    void aModelThatDisagreesTooMuchOrCannotSupportALineIsRefused() {
        assertThatThrownBy(() -> Calibration.of(
                        PricingRule.SPREAD, MAIN_SPREAD, Rational.of(9, 13), Rational.of(1, 10), MARGINS))
                .isInstanceOf(Problem.class)
                .hasFieldOrPropertyWithValue("code", "CALIBRATION_REFUSED");
        assertThatThrownBy(() ->
                        Calibration.of(PricingRule.SPREAD, MAIN_SPREAD, Rational.of(99, 100), Rational.ONE, MARGINS))
                .hasFieldOrPropertyWithValue("code", "CALIBRATION_REFUSED");
        var calibration =
                Calibration.of(PricingRule.SPREAD, MAIN_SPREAD, Rational.of(1, 2), Rational.of(1, 10), MARGINS);
        // No margin of the model reaches three goals, so that side cannot lose.
        assertThatThrownBy(() -> calibration.share(Role.HOME, Rational.of(3, 2)))
                .hasFieldOrPropertyWithValue("code", "DEGENERATE_SELECTION");
    }

    @Test
    void aBetterHandicapNeverHasASmallerShare() {
        Random random = new Random(20261227L);
        for (int round = 0; round < 200; round++) {
            List<Score> scores = new ArrayList<>();
            for (int home = 0; home < 6; home++) {
                for (int away = 0; away < 6; away++) {
                    scores.add(new Score(home, away, 1 + random.nextInt(1000)));
                }
            }
            Rational main = Rational.of(random.nextInt(9) - 4, 4);
            Rational target = Rational.of(35 + random.nextInt(31), 100);
            var calibration = Calibration.of(PricingRule.SPREAD, main, target, Rational.ONE, scores);
            Rational before = Rational.ZERO;
            for (int step = -6; step <= 6; step++) {
                Rational line = main.plus(Rational.of(step, 4));
                Rational home = calibration.share(Role.HOME, line);
                assertThat(home).isGreaterThanOrEqualTo(before);
                assertThat(home.plus(calibration.share(Role.AWAY, line))).isEqualTo(Rational.ONE);
                before = home;
            }
        }
    }

    @Test
    void aLargeDistributionIsCalibrated() {
        List<Score> scores = new ArrayList<>();
        for (int home = 0; home <= 200; home += 4) {
            for (int away = 0; away < 49; away++) {
                scores.add(new Score(home, away, 1_000_000_000L));
            }
        }
        var calibration =
                Calibration.of(PricingRule.TOTAL, Rational.of(249, 2), Rational.of(1, 2), Rational.ONE, scores);

        var sides = List.of(
                new Pricer.Side("o", Role.OVER, calibration.share(Role.OVER, Rational.of(125, 1))),
                new Pricer.Side("u", Role.UNDER, calibration.share(Role.UNDER, Rational.of(125, 1))));
        assertThat(Pricer.derived(PricingRule.TOTAL, sides, Rational.of(21, 20), POLICY, down))
                .hasSize(2);
    }

    @Test
    void pushQuarterAndIrrationalMainLinesAreFoundToTheStep() {
        assertThat(exponent(Rational.ZERO, Rational.of(45, 53))).isEqualTo(3L << 31);
        assertThat(exponent(Rational.of(-1, 4), Rational.of(45, 59))).isEqualTo(3L << 31);
        // x is the square root of two, and its reciprocal.
        assertThat(exponent(MAIN_SPREAD, Rational.of(2, 3))).isEqualTo(6_074_000_999L);
        assertThat(exponent(MAIN_SPREAD, Rational.of(1, 3))).isEqualTo(3_037_000_499L);
    }

    @Test
    void aLineThatOnlyDiffersByPushesStaysAtTheMainShare() {
        // No margin of zero: the line 0 settles like -0.5, and what the search leaves over may not show.
        List<Score> scores = List.of(new Score(0, 1, 1), new Score(1, 0, 1));
        var calibration = Calibration.of(PricingRule.SPREAD, MAIN_SPREAD, Rational.of(2, 3), Rational.ONE, scores);

        assertThat(calibration.share(Role.HOME, Rational.ZERO)).isEqualTo(Rational.of(2, 3));
    }

    @Test
    void theWidestRangeIsCalibratedAtTheEndOfTheSearchAndAWiderOneRefused() {
        List<Score> ends = List.of(new Score(200, 0, 500_000_000_000_000L), new Score(0, 200, 500_000_000_000_000L));
        var power = java.math.BigInteger.valueOf(4).pow(400);
        var atFour = new Rational(power, power.add(java.math.BigInteger.ONE));

        assertThat(Calibration.of(PricingRule.SPREAD, Rational.ZERO, atFour, Rational.ONE, ends)
                        .exponent())
                .isEqualTo(1L << 34);
        assertThatThrownBy(() -> Calibration.of(
                        PricingRule.SPREAD,
                        Rational.ZERO,
                        Rational.of(1, 2),
                        Rational.ONE,
                        List.of(new Score(10_000, 0, 1), new Score(0, 1, 1))))
                .hasFieldOrPropertyWithValue("code", "UNSUPPORTED_RULE");
        assertThatThrownBy(() -> Calibration.of(
                        PricingRule.SPREAD, Rational.of(1, 10), Rational.of(1, 2), Rational.ONE, MARGINS))
                .hasFieldOrPropertyWithValue("code", "UNSUPPORTED_RULE");
    }

    @Test
    void roundedPricesKeepTheOrderOfTheLinesUnderBothRoundings() {
        Random random = new Random(7L);
        for (var ladder : List.of(down, Ladder.synthetic(Ladder.Rounding.NEAREST))) {
            for (int round = 0; round < 50; round++) {
                List<Score> scores = new ArrayList<>();
                for (int home = 0; home < 6; home += 2) {
                    for (int away = 0; away < 6; away++) {
                        scores.add(new Score(home, away, 1 + random.nextInt(50)));
                    }
                }
                var calibration =
                        Calibration.of(PricingRule.SPREAD, MAIN_SPREAD, Rational.of(1, 2), Rational.ONE, scores);
                Rational home = null;
                Rational away = null;
                for (int step = -4; step <= 4; step++) {
                    Rational line = MAIN_SPREAD.plus(Rational.of(step, 4));
                    var quotes = Pricer.derived(
                            PricingRule.SPREAD,
                            List.of(
                                    new Pricer.Side("h", Role.HOME, calibration.share(Role.HOME, line)),
                                    new Pricer.Side("a", Role.AWAY, calibration.share(Role.AWAY, line))),
                            Rational.of(21, 20),
                            POLICY,
                            ladder);
                    // A better home handicap pays home no more, and away no less.
                    if (home != null) {
                        assertThat(quotes.get(0).price().net()).isLessThanOrEqualTo(home);
                        assertThat(quotes.get(1).price().net()).isGreaterThanOrEqualTo(away);
                    }
                    home = quotes.get(0).price().net();
                    away = quotes.get(1).price().net();
                }
            }
        }
    }

    private static long exponent(Rational line, Rational target) {
        return Calibration.of(PricingRule.SPREAD, line, target, Rational.ONE, MARGINS)
                .exponent();
    }

    /** The seven lines from +0.25 down to -1.25, each as home and away. */
    private List<String> family(Calibration calibration, Rational overround) {
        List<String> prices = new ArrayList<>();
        for (int step = 0; step < 7; step++) {
            Rational line = QUARTER.minus(Rational.of(step, 4));
            prices.add(prices(Pricer.derived(
                    PricingRule.SPREAD,
                    List.of(
                            new Pricer.Side("h", Role.HOME, calibration.share(Role.HOME, line)),
                            new Pricer.Side("a", Role.AWAY, calibration.share(Role.AWAY, line))),
                    overround,
                    POLICY,
                    down)));
        }
        return prices;
    }

    private String total(Calibration calibration, Rational line, Rational overround) {
        return prices(Pricer.derived(
                PricingRule.TOTAL,
                List.of(
                        new Pricer.Side("o", Role.OVER, calibration.share(Role.OVER, line)),
                        new Pricer.Side("u", Role.UNDER, calibration.share(Role.UNDER, line))),
                overround,
                POLICY,
                down));
    }

    private static String prices(List<Quote> quotes) {
        return quotes.get(0).price().americanText() + " "
                + quotes.get(1).price().americanText();
    }
}
