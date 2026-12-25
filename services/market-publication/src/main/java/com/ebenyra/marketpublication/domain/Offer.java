package com.ebenyra.marketpublication.domain;

import java.time.Instant;

/**
 * What a book offers for one market of a profile: the published price version and whether it is open. An open offer
 * counts only until it expires, while its event is visible and while the board has not changed since it was published.
 *
 * @param cause why it is suspended, null when open
 * @param revision counts the changes of this offer
 * @param boardRevision the board revision it was published under
 */
public record Offer(State state, String cause, long version, long revision, long boardRevision, Instant validUntil) {

    public enum State {
        OPEN,
        SUSPENDED
    }

    public Offer suspended(String reason) {
        return new Offer(State.SUSPENDED, reason, version, revision + 1, boardRevision, validUntil);
    }

    public boolean available(EventBoard board, EventBoard.Visibility visibility, Instant now) {
        return state == State.OPEN
                && boardRevision == board.revision()
                && visibility != EventBoard.Visibility.NONE
                && now.isBefore(validUntil);
    }
}
