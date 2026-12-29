package com.ebenyra.pricingengine.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** An exact reduced fraction of bounded size. No value of it is ever an approximation. */
public record Rational(BigInteger numerator, BigInteger denominator) implements Comparable<Rational> {

    /** Above what bounded inputs produce, calibrated distributions included; a larger value is refused, never truncated. */
    private static final int MAX_BITS = 16_384;

    public static final Rational ZERO = of(0, 1);
    public static final Rational ONE = of(1, 1);

    public Rational {
        if (denominator.signum() == 0) {
            throw invalid("A denominator is never zero");
        }
        if (denominator.signum() < 0) {
            numerator = numerator.negate();
            denominator = denominator.negate();
        }
        BigInteger common = numerator.gcd(denominator);
        numerator = numerator.divide(common);
        denominator = denominator.divide(common);
        if (numerator.bitLength() > MAX_BITS || denominator.bitLength() > MAX_BITS) {
            throw invalid("The number is too large to be a price");
        }
    }

    public static Rational of(long numerator, long denominator) {
        return new Rational(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
    }

    public static Rational of(BigDecimal value) {
        return value.scale() > 0
                ? new Rational(value.unscaledValue(), BigInteger.TEN.pow(value.scale()))
                : new Rational(value.toBigIntegerExact(), BigInteger.ONE);
    }

    public Rational plus(Rational other) {
        return new Rational(
                numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                denominator.multiply(other.denominator));
    }

    public Rational minus(Rational other) {
        return plus(new Rational(other.numerator.negate(), other.denominator));
    }

    public Rational times(Rational other) {
        return new Rational(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
    }

    public Rational dividedBy(Rational other) {
        return new Rational(numerator.multiply(other.denominator), denominator.multiply(other.numerator));
    }

    public int signum() {
        return numerator.signum();
    }

    public Rational abs() {
        return new Rational(numerator.abs(), denominator);
    }

    public BigDecimal decimal(int scale, RoundingMode rounding) {
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), scale, rounding);
    }

    @Override
    public int compareTo(Rational other) {
        return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
    }

    @Override
    public String toString() {
        return numerator + "/" + denominator;
    }

    /** Reads the form written by {@link #toString}. */
    public static Rational parse(String text) {
        if (text == null || !text.matches("-?[0-9]{1,1300}/[0-9]{1,1300}")) {
            throw invalid("A fraction is written as numerator/denominator");
        }
        int slash = text.indexOf('/');
        return new Rational(new BigInteger(text.substring(0, slash)), new BigInteger(text.substring(slash + 1)));
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_NUMBER", message);
    }
}
