package com.ebenyra.marketpublication.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Keeps a statement of the event owner under the lock of the board. A change of the board is history and a fact; an
 * extension of the authority of a board that is on is a fact of its own.
 */
final class BoardObservation {

    private BoardObservation() {}

    /** @param restores whether lapsed or withdrawn authority of a board that is on counts again: only for putting on */
    static EventBoard record(
            BoardStore boards,
            BoardFacts facts,
            Scope scope,
            UUID eventId,
            EventBoard.Sporting sporting,
            Instant at,
            String actor,
            Duration maxAuthorityAge,
            boolean restores) {
        int stated = boards.ownerStated(scope.tenantId(), eventId, 0);
        EventBoard before = boards.lock(scope, eventId);
        boolean extending =
                restores || before.intent() != EventBoard.Intent.ON_BOARD || before.stated(at, maxAuthorityAge);
        boolean quarantined = boards.quarantined(eventId);
        // A fact of a later revision arrived after this read began, also when there was no board to lower.
        if (!quarantined) {
            if (stated > sporting.revision()) {
                throw Problem.conflict("OWNER_CHANGED", "The event owner stated a later revision meanwhile");
            }
            // Also what was read is remembered, so that a slower command of another book cannot use an older read.
            boards.ownerStated(scope.tenantId(), eventId, sporting.revision());
        }
        // A quarantined owner is not believed, so that not even a refused command restores authority.
        EventBoard after =
                quarantined ? before.distrusted() : before.observed(sporting, extending ? at : before.observedAt());
        boards.save(scope, eventId, after);
        if (after.revision() != before.revision()) {
            boards.record(scope, eventId, after, actor, "OWNER_STATE_CHANGED");
            facts.changed(scope, eventId, after);
        } else if (after.intent() == EventBoard.Intent.ON_BOARD
                && before.observedAt() != null
                && after.observedAt().isAfter(before.observedAt())) {
            facts.renewed(scope, eventId, boards.renewal(scope, eventId), after);
        }
        return after;
    }
}
