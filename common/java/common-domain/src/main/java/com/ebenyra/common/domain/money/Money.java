package com.ebenyra.common.domain.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An exact amount held as integer minor units of one currency.
 *
 * <p>Arithmetic is overflow-checked and never mixes currencies. The only operation that can lose
 * precision is {@link #times(BigDecimal, RoundingMode)}, which forces the caller to name the
 * rounding rule. Parsing never rounds: excess precision is an error.
 */
public record Money(CurrencyUnit currency, long minorUnits) implements Comparable<Money> {

    /** Plain decimal notation only: no exponent, plus sign, whitespace or leading zeros. */
    private static final Pattern PLAIN_DECIMAL = Pattern.compile("-?(0|[1-9][0-9]{0,17})(\\.[0-9]{1,8})?");

    public Money {
        Objects.requireNonNull(currency, "currency");
    }

    public static Money zero(CurrencyUnit currency) {
        return new Money(currency, 0L);
    }

    public static Money ofMinor(CurrencyUnit currency, long minorUnits) {
        return new Money(currency, minorUnits);
    }

    /** Parses the wire representation, a decimal string such as {@code "100.00"}. */
    public static Money parse(String amount, CurrencyUnit currency) {
        if (amount == null || !PLAIN_DECIMAL.matcher(amount).matches()) {
            throw new MoneyException("INVALID_AMOUNT", "Amount must be a plain decimal string");
        }
        BigDecimal value = new BigDecimal(amount);
        if (value.scale() > currency.scale()) {
            throw new MoneyException("INVALID_SCALE", "Amount has more decimals than the currency allows");
        }
        return fromExact(value, currency);
    }

    private static Money fromExact(BigDecimal value, CurrencyUnit currency) {
        try {
            return new Money(currency, value.movePointRight(currency.scale()).longValueExact());
        } catch (ArithmeticException e) {
            throw new MoneyException("AMOUNT_OUT_OF_RANGE", "Amount is outside the supported range");
        }
    }

    public BigDecimal toBigDecimal() {
        return BigDecimal.valueOf(minorUnits, currency.scale());
    }

    /** The wire representation, always with the full currency scale. */
    public String toAmountString() {
        return toBigDecimal().toPlainString();
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        try {
            return new Money(currency, Math.addExact(minorUnits, other.minorUnits));
        } catch (ArithmeticException e) {
            throw new MoneyException("AMOUNT_OUT_OF_RANGE", "Amount is outside the supported range");
        }
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        try {
            return new Money(currency, Math.subtractExact(minorUnits, other.minorUnits));
        } catch (ArithmeticException e) {
            throw new MoneyException("AMOUNT_OUT_OF_RANGE", "Amount is outside the supported range");
        }
    }

    public Money negate() {
        return zero(currency).minus(this);
    }

    /** Multiplies by an exact factor and rounds once, to the currency scale, with the named rule. */
    public Money times(BigDecimal factor, RoundingMode rounding) {
        Objects.requireNonNull(factor, "factor");
        Objects.requireNonNull(rounding, "rounding");
        return fromExact(toBigDecimal().multiply(factor).setScale(currency.scale(), rounding), currency);
    }

    public boolean isPositive() {
        return minorUnits > 0;
    }

    public boolean isNegative() {
        return minorUnits < 0;
    }

    public boolean isZero() {
        return minorUnits == 0;
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(minorUnits, other.minorUnits);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new MoneyException("CURRENCY_MISMATCH", "Currencies differ");
        }
    }

    @Override
    public String toString() {
        return toAmountString() + " " + currency.code();
    }
}
