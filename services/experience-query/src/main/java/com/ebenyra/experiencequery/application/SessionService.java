package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.Issuers;
import com.ebenyra.experiencequery.application.port.SessionStore;
import com.ebenyra.experiencequery.domain.RealtimeSession;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Temporary sandbox sessions for live connections. A caller opens one for a book it may read and gets a ticket that can
 * be used once, shortly. The session grants nothing more than the caller has: every use checks that the caller may
 * still read the book. It is not an identity provider, and the future Identity service replaces it.
 */
public class SessionService {

    private static final Duration TICKET = Duration.ofSeconds(30);
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final int MAX_LIVE = 200;

    private final SessionStore sessions;
    private final Issuers issuers;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public SessionService(SessionStore sessions, Issuers issuers, UnitOfWork transaction, Clock clock) {
        this.sessions = sessions;
        this.issuers = issuers;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** The ticket is handed out here only; the service keeps its digest. */
    public record Opened(UUID sessionId, String ticket, Instant ticketExpiresAt, Instant expiresAt) {
        @Override
        public String toString() {
            return "Opened " + sessionId;
        }
    }

    public Opened open(Scope scope, String caller, String credential, RealtimeSession.Audience audience) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant now = clock.instant();
        var session = new RealtimeSession(
                UUID.randomUUID(), scope, caller, issuers.fingerprint(credential), now.plus(LIFETIME), null, audience);
        transaction.run(() -> {
            if (sessions.live(scope, caller, now) >= MAX_LIVE) {
                throw new Problem(
                        ErrorKind.UNAVAILABLE, "TOO_MANY_SESSIONS", "Too many live sessions; try again later", true);
            }
            sessions.open(session, ticket, now.plus(TICKET));
        });
        return new Opened(session.id(), ticket, now.plus(TICKET), session.expiresAt());
    }

    /** A spent, expired, revoked or unknown ticket is one answer: there is no such session. */
    public RealtimeSession redeem(String ticket, Consumer<Scope> redeemer) {
        Instant now = clock.instant();
        return transaction.call(() -> {
            var session = sessions.redeem(ticket, now).orElseThrow(Problem::notFound);
            authorized(session, now);
            // A refusal here leaves the ticket unused.
            redeemer.accept(session.scope());
            return session;
        });
    }

    /** The session, if it may still be used. Asked before every read on its behalf. */
    public RealtimeSession require(UUID id) {
        Instant now = clock.instant();
        return transaction.snapshot(() -> authorized(sessions.find(id).orElseThrow(Problem::notFound), now));
    }

    public void revoke(UUID id, Scope scope, String caller, RealtimeSession.Audience audience) {
        transaction.run(() -> {
            if (!sessions.revoke(id, scope, caller, audience, clock.instant())) {
                throw Problem.notFound();
            }
        });
    }

    /** The session, if it may still be used and is for that audience. */
    public RealtimeSession require(UUID id, RealtimeSession.Audience audience) {
        var session = require(id);
        if (session.audience() != audience) {
            throw Problem.notFound();
        }
        return session;
    }

    /** Which of these are live staff sessions of the book, within the caller's transaction. */
    List<UUID> liveStaff(Scope scope, List<UUID> ids, Instant now) {
        return ids.stream()
                .filter(id -> sessions.find(id)
                        .filter(session -> session.audience() == RealtimeSession.Audience.STAFF
                                && session.scope().equals(scope)
                                && holds(session, now))
                        .isPresent())
                .toList();
    }

    public void removeEnded() {
        transaction.run(() -> sessions.removeEnded(clock.instant()));
    }

    private boolean holds(RealtimeSession session, Instant now) {
        return session.liveAt(now)
                && issuers.stillAuthorized(
                        session.caller(),
                        session.credentialSha256(),
                        session.scope(),
                        now,
                        session.audience().permission());
    }

    private RealtimeSession authorized(RealtimeSession session, Instant now) {
        if (!holds(session, now)) {
            throw Problem.notFound();
        }
        return session;
    }
}
