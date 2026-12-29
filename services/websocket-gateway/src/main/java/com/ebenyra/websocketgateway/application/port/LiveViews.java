package com.ebenyra.websocketgateway.application.port;

import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.TickerPage;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** S35, which owns the sessions and the log. A failure to get an answer is thrown as unavailable. */
public interface LiveViews {

    /** Uses a ticket up; empty when it opens nothing. */
    Optional<LiveSession> redeem(String ticket);

    /** Changes since a position, on behalf of a session; empty when the session is over. */
    Optional<Changes> changes(UUID session, String cursor);

    /** The markets and prices of an event as a player of the session's book reads them; empty when not shown. */
    Optional<String> markets(UUID session, String eventId);

    /** The ticker of a book for the staff sessions asked about; nothing is read when none of them is live. */
    TickerPage ticker(UUID tenantId, UUID bookId, List<UUID> sessions, String cursor);
}
