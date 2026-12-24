package com.ebenyra.pricingengine.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A price as its exact net return: what a full win pays on one unit staked, beyond the stake. American and decimal
 * forms are conversions of it; showing one never changes it.
 */
public record Odds(Rational net) implements Comparable<Odds> {

    private static final Rational HUNDRED = Rational.of(100, 1);

    public Odds {
        if (net.signum() <= 0) {
            throw invalid("A price pays more than the stake");
        }
    }

    /** +A or -A with A of at least 100. +100 and -100 are one price. */
    public static Odds american(String text) {
        if (text == null || !text.matches("[+-][0-9]{3,7}")) {
            throw invalid("American odds are a signed whole number of at least 100");
        }
        long value = Long.parseLong(text);
        long size = Math.abs(value);
        if (size < 100) {
            throw invalid("American odds are a signed whole number of at least 100");
        }
        return new Odds(value > 0 ? Rational.of(size, 100) : Rational.of(100, size));
    }

    /** A total factor above 1, with at most six decimals. */
    public static Odds decimal(String text) {
        if (text == null || !text.matches("[0-9]{1,7}(\\.[0-9]{1,6})?")) {
            throw invalid("Decimal odds are a number above 1 with at most six decimals");
        }
        return new Odds(Rational.of(new BigDecimal(text)).minus(Rational.ONE));
    }

    /** The total factor, stake included. */
    public Rational factor() {
        return net.plus(Rational.ONE);
    }

    /** The share that the price implies: the reciprocal of its factor. */
    public Rational implied() {
        return Rational.ONE.dividedBy(factor());
    }

    /** For display: rounded to a whole American number, never against the payer of the price. */
    public String americanText() {
        Rational shown =
                net.compareTo(Rational.ONE) >= 0 ? net.times(HUNDRED) : Rational.ZERO.minus(HUNDRED.dividedBy(net));
        String value = shown.decimal(0, RoundingMode.FLOOR).toPlainString();
        return value.startsWith("-") ? value : "+" + value;
    }

    /** For display: the factor rounded down to four decimals. */
    public String decimalText() {
        return factor().decimal(4, RoundingMode.FLOOR).toPlainString();
    }

    @Override
    public int compareTo(Odds other) {
        return net.compareTo(other.net);
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_ODDS", message);
    }
}
