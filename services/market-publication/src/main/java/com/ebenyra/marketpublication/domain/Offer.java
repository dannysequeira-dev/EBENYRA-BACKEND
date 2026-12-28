package com.ebenyra.marketpublication.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;

/**
 * What a book offers for one market of a profile: the published price version and whether it is open. An open offer
 * counts only until it expires, while its event is visible and while the board has not changed since it was published.
 * A trader's hold stays through later publications until it is resumed; a closed market is never offered again.
 *
 * @param cause why it is not open, null when open
 * @param revision counts the changes of this offer
 * @param boardRevision the board revision it was published under
 */
public record Offer(State state, String cause, long version, long revision, long boardRevision, Instant validUntil) {

    public static final String TRADER_HOLD = "TRADER_SUSPENDED";
    public static final String MAIN_NOT_OFFERED = "MAIN_NOT_OFFERED";

    public enum State {
        OPEN,
        SUSPENDED,
        CLOSED
    }

    public boolean held() {
        return state == State.SUSPENDED && TRADER_HOLD.equals(cause);
    }

    public Offer suspended(String reason) {
        requireNotClosed();
        return new Offer(State.SUSPENDED, reason, version, revision + 1, boardRevision, validUntil);
    }

    public Offer closed() {
        requireNotClosed();
        return new Offer(State.CLOSED, "TRADER_CLOSED", version, revision + 1, boardRevision, validUntil);
    }

    /** Only a trader's hold is lifted; anything else needs a new publication. */
    public Offer resumed(EventBoard board, EventBoard.Visibility visibility, Instant now) {
        if (!held()) {
            throw Problem.conflict("NOT_HELD", "Only a market that a trader suspended is resumed");
        }
        if (boardRevision != board.revision()
                || visibility == EventBoard.Visibility.NONE
                || !now.isBefore(validUntil)) {
            throw Problem.conflict("REPUBLISH_REQUIRED", "The published price no longer stands");
        }
        return new Offer(State.OPEN, null, version, revision + 1, boardRevision, validUntil);
    }

    public void requireNotClosed() {
        if (state == State.CLOSED) {
            throw Problem.conflict("MARKET_CLOSED", "A closed market is not offered again");
        }
    }

    public boolean available(EventBoard board, EventBoard.Visibility visibility, Instant now) {
        return state == State.OPEN
                && boardRevision == board.revision()
                && visibility != EventBoard.Visibility.NONE
                && now.isBefore(validUntil);
    }
}
