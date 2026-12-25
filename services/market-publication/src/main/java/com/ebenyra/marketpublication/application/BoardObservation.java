package com.ebenyra.marketpublication.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Instant;
import java.util.UUID;

/** Keeps a statement of the event owner under the lock of the board; a change of the board is history and a fact. */
final class BoardObservation {

    private BoardObservation() {}

    static EventBoard record(
            BoardStore boards,
            BoardFacts facts,
            Scope scope,
            UUID eventId,
            EventBoard.Sporting sporting,
            Instant at,
            String actor) {
        EventBoard before = boards.lock(scope, eventId);
        // A quarantined owner is not believed, so that not even a refused command restores authority.
        EventBoard after = boards.quarantined(eventId) ? before.distrusted() : before.observed(sporting, at);
        boards.save(scope, eventId, after);
        if (after.revision() != before.revision()) {
            boards.record(scope, eventId, after, actor, "OWNER_STATE_CHANGED");
            facts.changed(scope, eventId, after);
        }
        return after;
    }
}
