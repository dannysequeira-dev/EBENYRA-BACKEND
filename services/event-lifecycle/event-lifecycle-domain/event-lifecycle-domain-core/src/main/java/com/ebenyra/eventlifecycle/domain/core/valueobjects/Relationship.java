package com.ebenyra.eventlifecycle.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;

/** An explicit link between two fixtures. It never changes a status, a market or a settlement. */
public record Relationship(UUID id, RelationType type, UUID sourceId, UUID targetId) {

    public static Relationship of(UUID id, RelationType type, UUID source, UUID target) {
        if (source.equals(target)) {
            throw Problem.invalid("INVALID_RELATIONSHIP", "A fixture is not related to itself");
        }
        // RELATED has no direction: one order, so that the reverse is the same link.
        boolean swap = type == RelationType.RELATED && source.compareTo(target) > 0;
        return new Relationship(id, type, swap ? target : source, swap ? source : target);
    }
}
