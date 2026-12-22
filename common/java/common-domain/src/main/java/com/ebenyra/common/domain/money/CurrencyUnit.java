package com.ebenyra.common.domain.money;

import java.util.Map;

/**
 * A currency the platform is configured to hold, with its minor-unit scale.
 *
 * <p>The registry is closed on purpose: an unknown code is rejected instead of guessing a scale.
 * Only the ISO 4217 test code is registered while the platform handles synthetic funds. Registering
 * a real currency is an ADR-006 change.
 */
public record CurrencyUnit(String code, int scale) {

    public static final CurrencyUnit XTS = new CurrencyUnit("XTS", 2);

    private static final Map<String, CurrencyUnit> SUPPORTED = Map.of(XTS.code(), XTS);

    public static CurrencyUnit of(String code) {
        CurrencyUnit unit = code == null ? null : SUPPORTED.get(code);
        if (unit == null) {
            throw new MoneyException("UNSUPPORTED_CURRENCY", "Unsupported currency code");
        }
        return unit;
    }

    public CurrencyUnit {
        if (code == null || !code.matches("[A-Z]{3}") || scale < 0 || scale > 8) {
            throw new MoneyException("UNSUPPORTED_CURRENCY", "Invalid currency definition");
        }
    }
}
