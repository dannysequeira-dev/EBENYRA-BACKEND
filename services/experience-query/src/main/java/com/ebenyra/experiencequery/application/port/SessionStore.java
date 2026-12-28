package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.RealtimeSession;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The sessions of live connections. */
public interface SessionStore {

    /** Keeps the session and a digest of its ticket, never the ticket. */
    void open(RealtimeSession session, String ticket, Instant ticketExpiresAt);

    /** How many sessions of a caller in a book are still live. */
    int live(Scope scope, String caller, Instant now);

    /** Uses a ticket up: the session it opens, once, and only while ticket and session hold. */
    Optional<RealtimeSession> redeem(String ticket, Instant now);

    Optional<RealtimeSession> find(UUID id);

    /** Whether the caller had such a session in that book; revoking again changes nothing. */
    boolean revoke(UUID id, Scope scope, String caller, RealtimeSession.Audience audience, Instant now);

    void removeEnded(Instant now);
}
