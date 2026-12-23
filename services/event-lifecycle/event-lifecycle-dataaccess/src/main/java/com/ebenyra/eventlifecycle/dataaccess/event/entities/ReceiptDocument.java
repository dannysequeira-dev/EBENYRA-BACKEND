package com.ebenyra.eventlifecycle.dataaccess.event.entities;

import java.util.List;
import java.util.UUID;

/** The stored answer of a command. */
public record ReceiptDocument(List<FixtureDocument> fixtures, Link relationship) {

    public ReceiptDocument {
        fixtures = List.copyOf(fixtures);
    }

    public record Link(UUID id, String type, UUID sourceId, UUID targetId) {}
}
