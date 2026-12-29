package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Calculation;
import com.ebenyra.experiencequery.domain.ListedEvent;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.experiencequery.domain.Offering;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** The rows of the projection. Every write is guarded by the revision it carries, so that order does not matter. */
public interface ProjectionStore {

    /** The generation that facts are applied to. A rebuild waits until the transaction ends. */
    long generationForFacts();

    /** Whether the view may be read: not while it is being rebuilt. */
    boolean readable();

    /** Starts the next generation: closes the view for reading and forgets what was distrusted. */
    long beginRebuild();

    /** Closes the view until an asked rebuild, and supersedes a rebuild that is under way. */
    void block();

    /** Whether no rebuild was left unfinished. */
    boolean whole();

    /** Removes the rows of the view. */
    void clear();

    /** Whether no later rebuild has started; the answer holds until the transaction ends. */
    boolean rebuilding(long generation);

    /** Opens the view of this generation for reading. */
    void activate(long generation);

    /** Keeps the board unless a later or the same revision is held. */
    void board(Scope scope, BoardRow row);

    /** Keeps the extension for the board revision it names; an earlier time or revision changes nothing. */
    void authority(Scope scope, UUID eventId, long boardRevision, Instant until);

    /** Keeps the offer unless a later or the same revision is held; says whether it was kept. */
    boolean offer(Scope scope, OfferRow row);

    /** Keeps the main line of a family unless a later or the same revision of it is held. */
    void mainLine(Scope scope, MainLine line);

    /** Those of one profile, of all the events at once. */
    List<MainLine> mainLines(Scope scope, List<UUID> eventIds, UUID profileId);

    /** Hides the event for good in this projection: its facts contradict each other. */
    void distrust(Scope scope, UUID eventId);

    /** The board with the authority that counts for its revision, unless the event is distrusted. */
    Optional<BoardRow> find(Scope scope, UUID eventId);

    /** What a list is narrowed to; a null part narrows nothing. */
    record Filter(UUID sportId, UUID competitionId, UUID seasonId, Instant startFrom, Instant startTo) {}

    /** The last event of a page. A null start stands for none stated, which sorts last. */
    record Position(Instant scheduledStart, UUID eventId) {}

    /**
     * Events that may be shown now and have the card of their revision, by scheduled start and then identifier, after
     * the position or from the first one.
     */
    List<ListedEvent> visible(
            Scope scope, List<String> statuses, Instant now, Filter filter, Position after, int limit);

    /** One such event, whatever its sporting status among those given. */
    Optional<ListedEvent> shown(Scope scope, UUID eventId, List<String> statuses, Instant now);

    /** Those of the events that may be shown, read at once. */
    List<ListedEvent> shown(Scope scope, List<UUID> eventIds, List<String> statuses, Instant now);

    /** What the events that may be shown now, of the given sporting statuses, are offered under. */
    Offering offering(Scope scope, List<String> statuses, Instant now);

    /** The generation of the view, without holding it. */
    long generation();

    List<OfferRow> offers(Scope scope, UUID eventId);

    /** The offers of one profile for markets of those templates, derived ones left out, of all the events at once. */
    List<OfferRow> offers(Scope scope, List<UUID> eventIds, UUID profileId, Set<UUID> templateIds);

    /** The calculations that the offers of one profile name, of all the events at once. */
    List<Calculation> calculations(Scope scope, List<UUID> eventIds, UUID profileId);

    /** What the profile offers for the market, or offered. */
    Optional<OfferRow> offer(Scope scope, UUID profileId, UUID marketId);
}
