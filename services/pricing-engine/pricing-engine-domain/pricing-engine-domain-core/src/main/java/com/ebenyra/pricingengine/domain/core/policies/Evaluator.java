package com.ebenyra.pricingengine.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import com.ebenyra.pricingengine.domain.core.valueobjects.Score;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.function.Function;

/**
 * The effective share of a selection over a finite distribution: a / (a + b), where a is the mass of full wins plus
 * half the mass of half wins and b the same for losses. A push counts for neither side. A quarter line is half a stake
 * on each of the two adjacent half-step lines.
 */
public final class Evaluator {

    private static final Rational MAX_LINE = Rational.of(1_000, 1);
    private static final Rational QUARTER = Rational.of(1, 4);

    private Evaluator() {}

    /** A line in quarter steps. The line of a spread is the handicap of the home side. */
    public static Rational line(String text) {
        if (text == null || !text.matches("[+-]?[0-9]{1,4}(\\.[0-9]{1,4})?")) {
            throw invalid("A line is a number in quarter steps");
        }
        Rational line = Rational.of(new BigDecimal(text));
        if (!line.dividedBy(QUARTER).denominator().equals(BigInteger.ONE)
                || line.abs().compareTo(MAX_LINE) > 0) {
            throw invalid("A line is a number in quarter steps");
        }
        return line;
    }

    public static Rational share(PricingRule rule, Role role, Rational line, List<Score> scores) {
        return share(rule, role, line, scores, score -> BigInteger.valueOf(score.weight()));
    }

    /** The same with other weights than the scores carry. */
    static Rational share(
            PricingRule rule, Role role, Rational line, List<Score> scores, Function<Score, BigInteger> weights) {
        if (rule == PricingRule.MANUAL_PARTITION || !rule.accepts(rolesOf(rule, role))) {
            throw invalid("No registered evaluator covers this selection");
        }
        if (rule.lined() != (line != null)) {
            throw invalid("A total and a spread need a line, and no other rule takes one");
        }
        boolean quarter =
                line != null && line.times(Rational.of(2, 1)).denominator().intValue() != 1;
        List<Rational> lines = !rule.lined()
                ? java.util.Arrays.asList((Rational) null, null)
                : quarter ? List.of(line.minus(QUARTER), line.plus(QUARTER)) : List.of(line, line);
        // Added as whole numbers and reduced once: calibrated weights are large.
        BigInteger wins = BigInteger.ZERO;
        BigInteger losses = BigInteger.ZERO;
        for (Score score : scores) {
            BigInteger weight = weights.apply(score);
            for (Rational half : lines) {
                int result = result(rule, role, half, score);
                if (result > 0) {
                    wins = wins.add(weight);
                } else if (result < 0) {
                    losses = losses.add(weight);
                }
            }
        }
        if (wins.signum() == 0 || losses.signum() == 0) {
            throw Problem.conflict("DEGENERATE_SELECTION", "A selection that cannot win or cannot lose has no price");
        }
        return new Rational(wins, wins.add(losses));
    }

    /** 1 for a win, -1 for a loss, 0 for a push. */
    private static int result(PricingRule rule, Role role, Rational line, Score score) {
        int margin = score.home() - score.away();
        return switch (rule) {
            case TOTAL -> {
                int over =
                        Rational.of(score.home() + score.away(), 1).minus(line).signum();
                yield role == Role.OVER ? over : -over;
            }
            case SPREAD -> {
                int home = Rational.of(margin, 1).plus(line).signum();
                yield role == Role.HOME ? home : -home;
            }
            case THREE_WAY -> holds(role, margin) ? 1 : -1;
            case DRAW_NO_BET -> margin == 0 ? 0 : holds(role, margin) ? 1 : -1;
            case DOUBLE_CHANCE -> holds(role, margin) ? 1 : -1;
            case MANUAL_PARTITION -> throw invalid("No registered evaluator covers this selection");
        };
    }

    private static boolean holds(Role role, int margin) {
        return switch (role) {
            case HOME -> margin > 0;
            case AWAY -> margin < 0;
            case DRAW -> margin == 0;
            case HOME_OR_DRAW -> margin >= 0;
            case DRAW_OR_AWAY -> margin <= 0;
            case HOME_OR_AWAY -> margin != 0;
            case OVER, UNDER, OTHER -> throw invalid("No registered evaluator covers this selection");
        };
    }

    /** The complete role set of the rule when the role belongs to it, to reuse the rule's own check. */
    private static List<Role> rolesOf(PricingRule rule, Role role) {
        List<Role> all = switch (rule) {
            case TOTAL -> List.of(Role.OVER, Role.UNDER);
            case SPREAD, DRAW_NO_BET -> List.of(Role.HOME, Role.AWAY);
            case THREE_WAY -> List.of(Role.HOME, Role.DRAW, Role.AWAY);
            case DOUBLE_CHANCE -> List.of(Role.HOME_OR_DRAW, Role.HOME_OR_AWAY, Role.DRAW_OR_AWAY);
            case MANUAL_PARTITION -> List.of();
        };
        return all.contains(role) ? all : List.of();
    }

    private static Problem invalid(String message) {
        return Problem.invalid("UNSUPPORTED_RULE", message);
    }
}
