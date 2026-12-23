package com.ebenyra.marketcatalog.domain.core.valueobjects;

import java.util.UUID;

/** A named outcome or a participant of the fixture, never a price or a bet. */
public record SelectionOption(String outcome, UUID participantId) {

    /** Unique within its market. */
    public String key() {
        return outcome != null ? "OUTCOME:" + outcome : "PARTICIPANT:" + participantId;
    }
}
