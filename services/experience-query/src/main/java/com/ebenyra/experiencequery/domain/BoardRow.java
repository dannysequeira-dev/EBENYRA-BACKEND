package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * The board of an event as last told.
 *
 * @param authorityUntil until when it may be shown, null when no authority counts
 */
public record BoardRow(
        UUID eventId, long revision, String intent, String sportingStatus, int ownerRevision, Instant authorityUntil) {

    /** Whether the event may be shown now. Anything not said to be so is not. */
    public boolean visible(Instant now) {
        return "ON_BOARD".equals(intent)
                && ("SCHEDULED".equals(sportingStatus) || "IN_PROGRESS".equals(sportingStatus))
                && authorityUntil != null
                && now.isBefore(authorityUntil);
    }
}
