package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.experiencequery.domain.TickerEntry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The ticker of a book and what it needs to say old values and to attribute a change. */
public interface TickerStore {

    /** Held until the transaction ends; every writer of a book's ticker takes it first. */
    void lock(Scope scope);

    long append(Scope scope, TickerEntry entry);

    /** What the ticker last said was on offer. */
    record Published(long priceVersion, String state, String line, List<OfferRow.Selection> odds) {
        public Published {
            odds = List.copyOf(odds);
        }
    }

    Optional<Published> published(Scope scope, UUID profileId, UUID marketId);

    void keepPublished(Scope scope, UUID profileId, UUID marketId, Published published);

    /** False when this state of the instruction was taken before. */
    boolean take(Scope scope, UUID instructionId, String state, Instant recordedByOwner);

    /** Who made a generation of prices and from what. */
    record Origin(UUID instructionId, String actor, String reason, List<From> markets) {
        public Origin {
            markets = List.copyOf(markets);
        }
    }

    record From(UUID marketId, String strategy, String source, UUID movedFrom) {}

    Optional<Origin> origin(Scope scope, UUID generationId);

    void keepOrigin(Scope scope, UUID generationId, Origin origin);

    /** A published entry whose instruction is not known yet. */
    record Awaiting(long sequence, UUID eventId, UUID profileId, UUID marketId) {}

    void await(Scope scope, UUID generationId, Awaiting awaiting);

    /** The entries waiting for the generation, which wait no longer. */
    List<Awaiting> claim(Scope scope, UUID generationId);

    /** The epoch of the book's cursors and the sequence up to which entries are gone. */
    record Stream(long epoch, long prunedThrough) {}

    Stream stream(Scope scope);

    /** Entries after the sequence, oldest first. */
    List<TickerEntry> after(Scope scope, long sequence, int limit);

    /** The newest entries, oldest first. */
    List<TickerEntry> newest(Scope scope, int limit);

    /** Keeps the newest entries, and forgets the keys and origins recorded before the time. */
    void prune(Scope scope, int keep, Instant remembered);

    /** Starts a new epoch and takes what the view now offers as what was last published, without entries. */
    void restart(Scope scope);

    Optional<Instant> succeededAt(Scope scope);

    /** Where the trading feed is read from; empty before the first read. */
    Optional<Instant> readFrom(Scope scope);

    void readUpTo(Scope scope, Instant from);

    /** A read that succeeded, also one that found nothing. */
    void succeeded(Scope scope, Instant at);
}
