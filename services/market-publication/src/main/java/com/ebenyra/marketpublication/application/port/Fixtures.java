package com.ebenyra.marketpublication.application.port;

import com.ebenyra.marketpublication.domain.EventBoard;
import java.util.Optional;
import java.util.UUID;

/** A bounded read of the event owner. Empty means that the owner knows no such event; failure is thrown. */
public interface Fixtures {

    Optional<EventBoard.Sporting> find(UUID tenantId, UUID bookId, UUID eventId);
}
