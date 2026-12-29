package com.ebenyra.sportsfeedadapter.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The durable record of an accepted message: what the provider said and the mapping it was read with. Accepted means
 * accepted for processing: it says nothing about a price being published.
 */
public record Receipt(
        UUID id,
        Proposal proposal,
        String payloadHash,
        UUID marketId,
        int marketRevision,
        int mappingVersion,
        List<FeedMapping.MappedSelection> selections,
        Instant receivedAt) {

    public Receipt {
        selections = List.copyOf(selections);
    }
}
