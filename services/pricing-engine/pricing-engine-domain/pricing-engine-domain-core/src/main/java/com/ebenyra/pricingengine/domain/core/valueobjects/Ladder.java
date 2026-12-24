package com.ebenyra.pricingengine.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The allowed prices of one version, in increasing order. A price outside it is refused, never moved inside. */
public record Ladder(String version, Rounding rounding, List<Odds> steps) {

    /** DOWN never pays more than was asked; NEAREST takes the lower of two equally near steps. */
    public enum Rounding {
        DOWN,
        NEAREST
    }

    public static final int MAX_STEPS = 20_000;

    public Ladder {
        if (version == null || version.isBlank() || version.length() > 100 || rounding == null) {
            throw invalid("A ladder has a version and a rounding rule");
        }
        if (steps == null || steps.isEmpty() || steps.size() > MAX_STEPS) {
            throw invalid("A ladder has between 1 and " + MAX_STEPS + " prices");
        }
        for (int i = 1; i < steps.size(); i++) {
            if (steps.get(i - 1).compareTo(steps.get(i)) >= 0) {
                throw invalid("The prices of a ladder increase strictly");
            }
        }
        steps = List.copyOf(steps);
    }

    /** American ticks of one unit up to 200 and of five beyond, on both sides of even money. Synthetic. */
    public static Ladder synthetic(Rounding rounding) {
        List<Odds> steps = new ArrayList<>();
        for (long size = 10_000; size > 100; size -= size > 200 ? 5 : 1) {
            steps.add(new Odds(Rational.of(100, size)));
        }
        for (long size = 100; size <= 10_000; size += size >= 200 ? 5 : 1) {
            steps.add(new Odds(Rational.of(size, 100)));
        }
        return new Ladder("synthetic-american/1", rounding, steps);
    }

    public boolean holds(Odds price) {
        return Collections.binarySearch(steps, price) >= 0;
    }

    public Odds snap(Odds price) {
        int found = Collections.binarySearch(steps, price);
        if (found >= 0) {
            return steps.get(found);
        }
        int above = -found - 1;
        if (above == 0 || above == steps.size()) {
            throw Problem.conflict("OUTSIDE_LADDER", "The price is outside the ladder");
        }
        Odds lower = steps.get(above - 1);
        if (rounding == Rounding.DOWN) {
            return lower;
        }
        Odds upper = steps.get(above);
        return upper.net().minus(price.net()).compareTo(price.net().minus(lower.net())) < 0 ? upper : lower;
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_LADDER", message);
    }
}
