package com.ebenyra.tradingoperations.domain;

import java.util.List;
import java.util.UUID;

/**
 * Where a profile stands on an event.
 *
 * @param activeInstructionId the instruction in flight, or null
 * @param members the markets of the last published calculation
 */
public record EventControl(UUID activeInstructionId, List<UUID> members) {
    public EventControl {
        members = List.copyOf(members);
    }
}
