package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The log of visible changes of each book. Changes append themselves; this reads it. */
public interface StreamStore {

    /** Where the log of a book stands. */
    record Head(UUID epoch, long lastSequence, long oldestKept) {}

    record Entry(long sequence, UUID eventId, boolean wasVisible) {}

    Optional<Head> head(Scope scope);

    List<Entry> after(Scope scope, long sequence, int limit);

    /** Gives a book its log if it has none, so that a position can be taken before anything changes. */
    void open(Scope scope);

    /** Ends every position taken before. */
    void restart();

    /** Appends an entry for each event whose board authority or offer ran out since the last call. */
    void lapsed(Scope scope, Instant until);
}
