package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One calculation that offers of a profile name for an event, with the latest of their expiries. Enough to judge whether
 * the unlocked offers of the profile name more than one, without reading them all.
 */
public record Calculation(UUID eventId, String state, long boardRevision, UUID generationId, Instant validUntil) {

    /** Whether the unlocked offers told of here name more than one calculation. */
    public static boolean mixed(List<Calculation> ofEvent, long shownBoardRevision, Instant now) {
        return unlocked(ofEvent, shownBoardRevision, now).size() > 1;
    }

    /** The one calculation that the unlocked offers name, null when none or several do. */
    public static UUID current(List<Calculation> ofEvent, long shownBoardRevision, Instant now) {
        var named = unlocked(ofEvent, shownBoardRevision, now);
        return named.size() == 1 ? named.getFirst() : null;
    }

    private static List<UUID> unlocked(List<Calculation> ofEvent, long shownBoardRevision, Instant now) {
        return ofEvent.stream()
                .filter(one -> "OPEN".equals(one.state())
                        && one.boardRevision() == shownBoardRevision
                        && now.isBefore(one.validUntil()))
                .map(Calculation::generationId)
                .distinct()
                .toList();
    }
}
