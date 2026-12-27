package com.ebenyra.websocketgateway.application.port;

import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.LiveSession;
import java.util.Optional;
import java.util.UUID;

/** S35, which owns the sessions and the log. A failure to get an answer is thrown as unavailable. */
public interface LiveViews {

    /** Uses a ticket up; empty when it opens nothing. */
    Optional<LiveSession> redeem(String ticket);

    /** Changes since a position, on behalf of a session; empty when the session is over. */
    Optional<Changes> changes(UUID session, String cursor);
}
