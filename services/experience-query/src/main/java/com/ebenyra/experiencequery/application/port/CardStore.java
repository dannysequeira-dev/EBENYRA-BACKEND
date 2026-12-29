package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.EventCard;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The names and card of each event of the board, filled from their owners. A copy that can be dropped. */
public interface CardStore {

    /** An event of the board whose card is missing or of another revision than the board states. */
    record Missing(UUID eventId, int revision) {}

    /** At most {@code limit} of them, after the given event so that one that fails does not hide the rest. */
    List<Missing> missing(Scope scope, UUID after, int limit);

    boolean named(Scope scope, EventCard.Named named);

    /**
     * Keeps the card together with the names that were read for it; an older revision never replaces a newer. False,
     * and no card, when a name of the card is not held: a clear while reading has taken it, and it is read again.
     */
    boolean keep(Scope scope, EventCard card, Map<EventCard.Named, String> names);

    /** How many events of the board of this book are without a card. */
    int countMissing(Scope scope);

    void clear();
}
