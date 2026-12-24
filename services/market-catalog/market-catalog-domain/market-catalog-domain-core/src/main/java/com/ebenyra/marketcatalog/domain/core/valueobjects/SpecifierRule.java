package com.ebenyra.marketcatalog.domain.core.valueobjects;

import java.util.List;

/** One field of a specifier schema. Scale and unit belong to a DECIMAL, options to an OPTION. */
public record SpecifierRule(
        String name, SpecifierKind kind, boolean required, Integer scale, String unit, List<String> options) {
    public SpecifierRule {
        options = options == null ? List.of() : List.copyOf(options);
    }
}
