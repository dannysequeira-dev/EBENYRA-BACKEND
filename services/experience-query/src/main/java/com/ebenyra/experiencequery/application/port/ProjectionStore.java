package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The rows of the projection. Every write is guarded by the revision it carries, so that order does not matter. */
public interface ProjectionStore {

    /** Keeps the board unless a later or the same revision is held. */
    void board(Scope scope, BoardRow row);

    /** Keeps the extension for the board revision it names; an earlier time or revision changes nothing. */
    void authority(Scope scope, UUID eventId, long boardRevision, Instant until);

    /** Keeps the offer unless a later or the same revision is held. */
    void offer(Scope scope, OfferRow row);

    /** Hides the event for good in this projection: its facts contradict each other. */
    void distrust(Scope scope, UUID eventId);

    /** The board with the authority that counts for its revision, unless the event is distrusted. */
    Optional<BoardRow> find(Scope scope, UUID eventId);

    /** Events that may be shown now and have one of the statuses, after the given one in event order. */
    List<BoardRow> visible(Scope scope, List<String> statuses, Instant now, UUID afterEventId, int limit);

    List<OfferRow> offers(Scope scope, UUID eventId);
}
