package com.ebenyra.tradingoperations.domain;

import com.ebenyra.common.domain.identity.RequestHash;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What the market owner says a market is.
 *
 * @param specifiers values by name; the line, when the market has one, is the specifier {@code line}
 */
public record MarketDefinition(
        UUID eventId, UUID templateId, String periodCode, Map<String, String> specifiers, String state, int revision) {

    private static final String LINE = "line";

    public MarketDefinition {
        specifiers = Map.copyOf(specifiers);
    }

    /** Markets that differ only in their line are one family; a market without a numeric line has none. */
    public Optional<String> family() {
        if (!numeric(specifiers.get(LINE))) {
            return Optional.empty();
        }
        List<Object> identity = new ArrayList<>(List.of(eventId, templateId, periodCode));
        new TreeMap<>(specifiers).forEach((name, value) -> {
            if (!LINE.equals(name)) {
                identity.add(name);
                identity.add(value);
            }
        });
        return Optional.of(RequestHash.of(identity.toArray()));
    }

    private static boolean numeric(String value) {
        if (value == null) {
            return false;
        }
        try {
            new BigDecimal(value);
            return true;
        } catch (NumberFormatException notANumber) {
            return false;
        }
    }
}
