package com.ebenyra.pricingengine.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What each selection of a defined market means to a pricing rule. It is read from the definition and never taken
 * from a request.
 */
public final class SelectionRoles {

    /** A selection as its owner defines it: a named outcome or a participant. */
    public record Member(String key, String outcome, UUID participantId) {}

    /**
     * The sides of the model, both null when no model is used.
     *
     * @param named the side that the market names, or null
     */
    public record Sides(UUID home, UUID away, UUID named) {

        boolean modelled() {
            return home != null;
        }
    }

    private SelectionRoles() {}

    /** Roles by selection key; refused unless they are exactly the roles of the rule. */
    public static Map<String, Role> of(PricingRule rule, List<Member> members, Sides sides) {
        if (sides.modelled() && rule == PricingRule.SPREAD && sides.named() == null) {
            throw uncovered("Without a named side it is unknown whose line this is");
        }
        if (sides.named() != null && rule != PricingRule.SPREAD && rule != PricingRule.MANUAL_PARTITION) {
            throw uncovered("A condition on one side is not the result of the whole fixture");
        }
        List<UUID> participants = members.stream()
                .map(Member::participantId)
                .filter(java.util.Objects::nonNull)
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        Map<String, Role> roles = new LinkedHashMap<>();
        for (Member member : members) {
            roles.put(member.key(), role(rule, member, sides, participants));
        }
        if (!rule.accepts(List.copyOf(roles.values()))) {
            throw Problem.invalid("INCOMPLETE_BATCH", "The selections of the market are not those of its rule");
        }
        return roles;
    }

    /**
     * The selections whose home or away label is not known: without a model nothing says which participant or which
     * named side is at home. Their role only proves that a batch is complete and is never stated to a reader.
     */
    public static Set<String> unoriented(List<Member> members, Sides sides) {
        if (sides.modelled()) {
            return Set.of();
        }
        return members.stream()
                .filter(member -> member.participantId() != null
                        || "COVER".equals(member.outcome())
                        || "NOT_COVER".equals(member.outcome()))
                .map(Member::key)
                .collect(Collectors.toSet());
    }

    /** True when the named side of a spread is the away side, so that its line is the home line reversed. */
    public static boolean namesAway(Sides sides) {
        return sides.modelled() && sides.away().equals(sides.named());
    }

    private static Role role(PricingRule rule, Member member, Sides sides, List<UUID> participants) {
        String outcome = member.outcome();
        if (rule == PricingRule.MANUAL_PARTITION) {
            if (outcome != null && outcome.contains("_OR_")) {
                throw uncovered("Overlapping outcomes are not a partition");
            }
            return Role.OTHER;
        }
        if (member.participantId() != null) {
            if (!sides.modelled()) {
                return participants.indexOf(member.participantId()) == 0 ? Role.HOME : Role.AWAY;
            }
            if (member.participantId().equals(sides.home())) {
                return Role.HOME;
            }
            if (member.participantId().equals(sides.away())) {
                return Role.AWAY;
            }
            throw uncovered("A participant is not a side of the model");
        }
        boolean cover = "COVER".equals(outcome);
        if (rule == PricingRule.SPREAD && (cover || "NOT_COVER".equals(outcome))) {
            if (sides.named() == null
                    || sides.modelled()
                            && !sides.named().equals(sides.home())
                            && !sides.named().equals(sides.away())) {
                throw uncovered("Covering needs the side that the line belongs to");
            }
            return cover != namesAway(sides) ? Role.HOME : Role.AWAY;
        }
        for (Role role : Role.values()) {
            if (role != Role.OTHER && role.name().equals(outcome)) {
                return role;
            }
        }
        throw uncovered("No registered rule knows the outcome " + outcome);
    }

    private static Problem uncovered(String message) {
        return Problem.conflict("COVERAGE_MISMATCH", message);
    }
}
