package com.ebenyra.eventlifecycle.domain.service.dto.response;

import java.util.List;

/** One page. Separate pages are separate reads: they are not one snapshot under concurrent changes. */
public record EventPage(List<EventView> events, String next) {
    public EventPage {
        events = List.copyOf(events);
    }
}
