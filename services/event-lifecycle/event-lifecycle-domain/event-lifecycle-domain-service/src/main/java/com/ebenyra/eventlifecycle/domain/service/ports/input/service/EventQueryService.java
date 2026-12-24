package com.ebenyra.eventlifecycle.domain.service.ports.input.service;

import com.ebenyra.eventlifecycle.domain.service.dto.query.ListEvents;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventHistory;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventPage;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventView;
import java.util.UUID;

public interface EventQueryService {

    /** The named revision, or else the current one. */
    EventView get(UUID tenantId, UUID eventId, Integer revision);

    /** Revisions above the given one, oldest first. */
    EventHistory history(UUID tenantId, UUID eventId, int after, int limit);

    EventPage list(UUID tenantId, ListEvents query);
}
