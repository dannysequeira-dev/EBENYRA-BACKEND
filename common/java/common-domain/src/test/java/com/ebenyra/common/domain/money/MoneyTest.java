package com.ebenyra.common.domain.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {

    private static final long SEED = 20261128L;

    private static Money xts(String amount) {
        return Money.parse(amount, CurrencyUnit.XTS);
    }

    @Test
    void parsesAndFormatsAtCurrencyScale() {
        assertThat(xts("100").minorUnits()).isEqualTo(10_000L);
        assertThat(xts("100.5").toAmountString()).isEqualTo("100.50");
        assertThat(xts("-0.01").minorUnits()).isEqualTo(-1L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " 1", "1 ", "+1", "01", "1.", ".5", "1e3", "1,00", "NaN", "Infinity", "0x1"})
    void rejectsNonCanonicalNotation(String input) {
        assertThatThrownBy(() -> xts(input)).isInstanceOf(MoneyException.class);
    }

    @Test
    void neverRoundsWhileParsing() {
        assertThatThrownBy(() -> xts("1.001"))
                .isInstanceOfSatisfying(
                        MoneyException.class, e -> assertThat(e.code()).isEqualTo("INVALID_SCALE"));
        // Trailing zeros beyond the scale are also excess precision.
        assertThatThrownBy(() -> xts("1.000")).isInstanceOf(MoneyException.class);
    }

    @Test
    void rejectsOverflowInsteadOfWrapping() {
        Money max = Money.ofMinor(CurrencyUnit.XTS, Long.MAX_VALUE);
        Money one = Money.ofMinor(CurrencyUnit.XTS, 1);
        assertThatThrownBy(() -> max.plus(one)).isInstanceOf(MoneyException.class);
        assertThatThrownBy(() -> Money.ofMinor(CurrencyUnit.XTS, Long.MIN_VALUE).negate())
                .isInstanceOf(MoneyException.class);
        assertThatThrownBy(() -> xts("999999999999999999")).isInstanceOf(MoneyException.class);
    }

    @Test
    void rejectsUnknownAndMixedCurrencies() {
        assertThatThrownBy(() -> CurrencyUnit.of("USD")).isInstanceOf(MoneyException.class);
        Money other = Money.ofMinor(new CurrencyUnit("XXX", 2), 1);
        assertThatThrownBy(() -> xts("1").plus(other)).isInstanceOf(MoneyException.class);
        assertThatThrownBy(() -> xts("1").compareTo(other)).isInstanceOf(MoneyException.class);
    }

    @Test
    void multiplicationRoundsOnlyAsNamed() {
        Money stake = xts("0.05");
        BigDecimal odds = new BigDecimal("1.90"); // exact result 0.095
        assertThat(stake.times(odds, RoundingMode.DOWN)).isEqualTo(xts("0.09"));
        assertThat(stake.times(odds, RoundingMode.HALF_EVEN)).isEqualTo(xts("0.10"));
        assertThatThrownBy(() -> stake.times(odds, RoundingMode.UNNECESSARY)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void propertyAdditionIsExactlyReversibleAndRoundTrips() {
        Random random = new Random(SEED);
        for (int i = 0; i < 20_000; i++) {
            Money a = randomAmount(random);
            Money b = randomAmount(random);
            assertThat(a.plus(b).minus(b)).isEqualTo(a);
            assertThat(a.plus(b)).isEqualTo(b.plus(a));
            assertThat(xts(a.toAmountString())).isEqualTo(a);
        }
    }

    private static Money randomAmount(Random random) {
        long bound = 1_000_000_000_000L;
        return Money.ofMinor(CurrencyUnit.XTS, random.nextLong(-bound, bound));
    }
}
