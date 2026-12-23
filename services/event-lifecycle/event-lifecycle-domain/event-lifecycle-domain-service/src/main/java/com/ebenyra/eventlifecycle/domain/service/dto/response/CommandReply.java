package com.ebenyra.eventlifecycle.domain.service.dto.response;

import java.util.List;

/** The fixtures as the command left them, and the link that it made, if it made one. */
public record CommandReply(List<EventView> events, RelationshipView relationship) {
    public CommandReply {
        events = List.copyOf(events);
    }
}
