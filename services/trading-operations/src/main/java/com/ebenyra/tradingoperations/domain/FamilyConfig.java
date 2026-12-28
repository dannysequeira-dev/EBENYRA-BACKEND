package com.ebenyra.tradingoperations.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One version of how the alternate lines of a family are generated for a profile. A family is one template and period of
 * an event with every condition but the line; a trader names it by any market of it.
 *
 * @param above how many lines above the main line, in the order of the numbers
 * @param below how many lines below it
 * @param increment the distance between lines, a multiple of a quarter
 * @param minLine the lowest line that is generated, null for no bound of its own
 * @param maxLine the highest, likewise; both only narrow what the pricing policy allows
 */
public record FamilyConfig(
        UUID profileId,
        UUID eventId,
        UUID templateId,
        String periodCode,
        String conditions,
        long version,
        boolean enabled,
        int above,
        int below,
        String increment,
        String minLine,
        String maxLine,
        UUID modelId,
        String actor,
        String reason,
        Instant recordedAt) {

    /** One calculation prices at most 50 markets, the main line included. */
    public static final int MOST_ALTERNATES = 49;

    private static final BigDecimal QUARTER = new BigDecimal("0.25");
    private static final BigDecimal WIDEST_STEP = new BigDecimal("10");
    private static final BigDecimal FARTHEST = new BigDecimal("10000");

    /** The conditions of a market other than its line, in one order, so that equal families compare equal. */
    public static String conditionsOf(Map<String, String> specifiers) {
        return new TreeMap<>(specifiers)
                .entrySet().stream()
                        .filter(entry -> !"line".equals(entry.getKey()))
                        .map(entry -> entry.getKey() + "=" + entry.getValue())
                        .collect(Collectors.joining(";"));
    }

    public void requireWellFormed() {
        if (above < 0 || below < 0 || (long) above + below > MOST_ALTERNATES) {
            throw invalid("A family has at most " + MOST_ALTERNATES + " lines beside its main line");
        }
        BigDecimal step = number(increment);
        if (step == null
                || step.signum() <= 0
                || step.compareTo(WIDEST_STEP) > 0
                || step.remainder(QUARTER).signum() != 0) {
            throw invalid("The increment is a positive multiple of 0.25, at most 10");
        }
        BigDecimal lowest = bound(minLine);
        BigDecimal highest = bound(maxLine);
        if (lowest != null && highest != null && lowest.compareTo(highest) > 0) {
            throw invalid("The lowest line is above the highest");
        }
        if (enabled && modelId == null) {
            throw invalid("Alternate lines are priced by a model, which is named");
        }
    }

    /**
     * The alternate lines around a main line, lowest first, without the main line itself. A line outside the bounds is
     * not generated.
     */
    public List<String> alternates(String mainLine) {
        BigDecimal main = number(mainLine);
        if (main == null || main.remainder(QUARTER).signum() != 0) {
            throw invalid("A main line is a number in quarter steps");
        }
        if (!enabled) {
            return List.of();
        }
        BigDecimal step = number(increment);
        BigDecimal lowest = bound(minLine);
        BigDecimal highest = bound(maxLine);
        List<String> lines = new ArrayList<>(above + below);
        for (int offset = -below; offset <= above; offset++) {
            BigDecimal line = main.add(step.multiply(BigDecimal.valueOf(offset)));
            if (offset != 0
                    && (lowest == null || line.compareTo(lowest) >= 0)
                    && (highest == null || line.compareTo(highest) <= 0)) {
                lines.add(canonical(line));
            }
        }
        return List.copyOf(lines);
    }

    private static String canonical(BigDecimal line) {
        return line.signum() == 0 ? "0" : line.stripTrailingZeros().toPlainString();
    }

    private static BigDecimal bound(String text) {
        if (text == null) {
            return null;
        }
        BigDecimal value = number(text);
        if (value == null) {
            throw invalid("A bound is a number");
        }
        return value;
    }

    /** A plain decimal of a sensible size, or null. */
    private static BigDecimal number(String text) {
        if (text == null || !text.matches("-?[0-9]{1,5}(\\.[0-9]{1,4})?")) {
            return null;
        }
        BigDecimal value = new BigDecimal(text);
        return value.abs().compareTo(FARTHEST) <= 0 ? value : null;
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_FAMILY", message);
    }
}
