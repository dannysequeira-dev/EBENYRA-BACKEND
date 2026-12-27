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
    void restart(Instant now);

    /**
     * Locks the log of a book until the transaction ends, so that no change is recorded meanwhile, and answers up to
     * when it was last swept. What could be seen at that time may still be held by a client.
     */
    Instant lock(Scope scope);

    /** Events whose board authority or offer ran out after one time and by another. */
    List<UUID> lapsing(Scope scope, Instant after, Instant until);

    /** Appends an entry; to be called with the log locked. */
    void append(Scope scope, UUID eventId, boolean wasVisible);

    void swept(Scope scope, Instant until);
}
