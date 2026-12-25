package com.ebenyra.marketpublication.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * Whether one book offers one event, and on what sporting authority. The default is off. Taking an event off needs
 * nobody else; putting it on needs a fresh statement of the event owner, which counts only for a bounded time.
 *
 * @param revision counts the changes of the board, 0 before the first one
 * @param sportingStatus the status that the event owner stated last, null when it was never read
 * @param ownerRevision the revision of that statement
 */
public record EventBoard(Intent intent, long revision, String sportingStatus, int ownerRevision, Instant observedAt) {

    public enum Intent {
        ON_BOARD,
        OFF_BOARD
    }

    /** Where the event can be discovered. */
    public enum Visibility {
        SCHEDULE,
        LIVE,
        NONE
    }

    /** What the event owner states now. */
    public record Sporting(String status, int revision) {}

    private static final Set<String> TERMINAL = Set.of("ENDED", "CANCELLED", "ABANDONED");

    public static EventBoard initial() {
        return new EventBoard(Intent.OFF_BOARD, 0, null, 0, null);
    }

    public boolean closed() {
        return sportingStatus != null && TERMINAL.contains(sportingStatus);
    }

    /** Always possible: a later request to put it on has to name the new revision. */
    public EventBoard takeOff() {
        return new EventBoard(Intent.OFF_BOARD, revision + 1, sportingStatus, ownerRevision, observedAt);
    }

    /**
     * Records what the owner states, also when it stops the event from being put on. A terminal status stays, and an
     * older revision than the one seen is not believed. A change since the last statement raises the board revision,
     * so that nothing offered before it counts after it.
     */
    public EventBoard observed(Sporting sporting, Instant at) {
        if (sporting.revision() < ownerRevision) {
            throw Problem.conflict("OWNER_REGRESSED", "The event owner states an older revision than it did");
        }
        if (closed()) {
            return this;
        }
        boolean changed = sportingStatus != null
                && (ownerRevision != sporting.revision() || !sportingStatus.equals(sporting.status()));
        return new EventBoard(intent, changed ? revision + 1 : revision, sporting.status(), sporting.revision(), at);
    }

    /**
     * What a fact of the owner says. A fact never extends authority: it only lowers what is shown, and a status that
     * would raise it again waits for a fresh read. An older or repeated revision changes nothing.
     */
    public EventBoard reported(Sporting sporting) {
        if (closed() || sporting.revision() <= ownerRevision) {
            return this;
        }
        boolean raises = !bettable(sportingStatus) && bettable(sporting.status()) && observedAt != null;
        return new EventBoard(
                intent,
                sportingStatus == null ? revision : revision + 1,
                sporting.status(),
                sporting.revision(),
                raises ? Instant.EPOCH : observedAt);
    }

    /** Ends the authority, for an owner whose statements contradict each other. */
    public EventBoard distrusted() {
        if (observedAt == null || Instant.EPOCH.equals(observedAt)) {
            return this;
        }
        return new EventBoard(intent, revision + 1, sportingStatus, ownerRevision, Instant.EPOCH);
    }

    public EventBoard putOn(long expectedRevision) {
        if (expectedRevision != revision) {
            throw Problem.conflict("REVISION_CONFLICT", "The board has another revision");
        }
        if (closed()) {
            throw Problem.conflict("EVENT_CLOSED", "A finished event stays off");
        }
        if (!bettable(sportingStatus)) {
            throw Problem.conflict("EVENT_NOT_OFFERABLE", "Only a scheduled or running event is offered");
        }
        return new EventBoard(Intent.ON_BOARD, revision + 1, sportingStatus, ownerRevision, observedAt);
    }

    /** Computed on every read, so that an old statement stops counting without anything running. */
    public Visibility visibility(Instant now, Duration maxAuthorityAge) {
        if (intent != Intent.ON_BOARD || !bettable(sportingStatus) || !now.isBefore(observedAt.plus(maxAuthorityAge))) {
            return Visibility.NONE;
        }
        return "IN_PROGRESS".equals(sportingStatus) ? Visibility.LIVE : Visibility.SCHEDULE;
    }

    /** Whether the last statement of the owner still counts. */
    public boolean stated(Instant now, Duration maxAuthorityAge) {
        return observedAt != null && now.isBefore(observedAt.plus(maxAuthorityAge));
    }

    /**
     * Whether the authority still counts and is old enough to be asked for again. Lapsed or withdrawn authority is
     * never renewed by itself: only a command brings it back.
     */
    public boolean renewable(Instant now, Duration maxAuthorityAge) {
        return visibility(now, maxAuthorityAge) != Visibility.NONE
                && !now.isBefore(observedAt.plus(maxAuthorityAge.dividedBy(2)));
    }

    private static boolean bettable(String status) {
        return "SCHEDULED".equals(status) || "IN_PROGRESS".equals(status);
    }
}
