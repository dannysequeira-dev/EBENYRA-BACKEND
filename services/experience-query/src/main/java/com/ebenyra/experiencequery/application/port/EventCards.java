package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.EventCard;
import java.util.Optional;
import java.util.UUID;

/** Reads S07 about an event as it was at one revision. */
public interface EventCards {

    /** Empty when the owner knows no such revision. */
    Optional<EventCard> find(Scope scope, UUID eventId, int revision);
}
