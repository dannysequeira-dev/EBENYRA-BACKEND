package com.ebenyra.pricingengine.domain.core.valueobjects;

import java.util.List;
import java.util.Set;

/**
 * The registered payoff shapes that pricing knows, version 1 of each. They describe hypothetical scenarios for price
 * calculation only; they settle nothing and resolve no rule of a market definition.
 */
public enum PricingRule {
    TOTAL(Set.of(Role.OVER, Role.UNDER), true, true),
    SPREAD(Set.of(Role.HOME, Role.AWAY), true, true),
    THREE_WAY(Set.of(Role.HOME, Role.DRAW, Role.AWAY), false, true),
    DRAW_NO_BET(Set.of(Role.HOME, Role.AWAY), false, true),
    /** Its selections overlap: their shares never add to one and are never treated as a partition. */
    DOUBLE_CHANCE(Set.of(Role.HOME_OR_DRAW, Role.HOME_OR_AWAY, Role.DRAW_OR_AWAY), false, false),
    /** A complete set of exclusive outcomes that no model evaluates, such as a proposition. */
    MANUAL_PARTITION(Set.of(), false, true);

    private final Set<Role> roles;
    private final boolean lined;
    private final boolean partition;

    PricingRule(Set<Role> roles, boolean lined, boolean partition) {
        this.roles = roles;
        this.lined = lined;
        this.partition = partition;
    }

    /** Whether the rule needs the line of the market. */
    public boolean lined() {
        return lined;
    }

    /**
     * How many selections win in each result: the fair shares add to this number, so that the margin of a batch is
     * the sum of its implied shares divided by it, minus one.
     */
    public int winnersPerResult() {
        return this == DOUBLE_CHANCE ? 2 : 1;
    }

    /** Whether the shares of the selections add to one. */
    public boolean partition() {
        return partition;
    }

    /** True when the roles are exactly those of the rule, each once. */
    public boolean accepts(List<Role> stated) {
        if (this == MANUAL_PARTITION) {
            return stated.size() >= 2 && stated.stream().allMatch(Role.OTHER::equals);
        }
        return stated.size() == roles.size() && Set.copyOf(stated).equals(roles);
    }
}
