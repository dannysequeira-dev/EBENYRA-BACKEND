package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.BookAccess;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Sessions of the person who presents a handle. A person reaches the own sessions only. An ending that a check finds is
 * committed before the refusal.
 */
public class SessionService {

    private static final Duration ACTIVITY_GRAIN = Duration.ofMinutes(1);

    public record View(
            UUID sessionId,
            UUID subjectId,
            String audience,
            String assurance,
            Instant authenticatedAt,
            Instant idleExpiresAt,
            Instant expiresAt) {}

    public record Entry(UUID sessionId, String host, Instant createdAt, Instant lastActivityAt, boolean current) {}

    record Live(
            Sessions.Session session,
            Subjects.Subject subject,
            long epoch,
            Duration idle,
            Instant expiresAt,
            Optional<BookAccess> access) {
        Audience audience() {
            return session.host() == null ? Audience.STAFF : Audience.PLAYER;
        }
    }

    /**
     * NORMAL judges everything. RESTRICTED_TOO also admits a session that may only enrol a factor. ENDING is for ending
     * sessions and needs no directory: handle, host, epoch, subject state and the stored limits.
     */
    enum Use {
        NORMAL,
        RESTRICTED_TOO,
        ENDING
    }

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Directory directory;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Records records;
    private final Clock clock;

    public SessionService(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Records records,
            Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.directory = directory;
        this.subjects = subjects;
        this.sessions = sessions;
        this.records = records;
        this.clock = clock;
    }

    /** @param activity whether the person did something: only then is the idle time extended */
    public View current(String handle, String host, boolean activity) {
        return act(handle, host, Use.NORMAL, live -> {
            Sessions.Session session = live.session();
            Instant now = clock.instant();
            Instant last = session.lastActivityAt();
            if (activity && !now.isBefore(last.plus(ACTIVITY_GRAIN))) {
                sessions.touch(session.id(), now);
                last = now;
            }
            Instant idleEnd = last.plus(live.idle());
            return new View(
                    session.id(),
                    session.subjectId(),
                    session.host() == null ? Audience.STAFF.name() : Audience.PLAYER.name(),
                    session.assurance().name(),
                    session.authenticatedAt(),
                    idleEnd.isBefore(live.expiresAt()) ? idleEnd : live.expiresAt(),
                    live.expiresAt());
        });
    }

    public List<Entry> list(String handle, String host) {
        return act(
                handle,
                host,
                Use.NORMAL,
                live -> sessions.live(live.subject().id()).stream()
                        .map(session -> new Entry(
                                session.id(),
                                session.host(),
                                session.createdAt(),
                                session.lastActivityAt(),
                                session.id().equals(live.session().id())))
                        .toList());
    }

    /** Ends one session of the own subject; another identifier is not found and nothing changes. */
    public int end(Call call, String handle, String host, UUID sessionId) {
        return act(handle, host, Use.ENDING, live -> {
            if (live.session().restricted()) {
                return 0;
            }
            boolean own = sessions.live(live.subject().id()).stream()
                    .anyMatch(session -> session.id().equals(sessionId));
            return own && sessions.end(sessionId, "ENDED_BY_PERSON", clock.instant())
                    ? revoked(call, live, 1, "ENDED_BY_PERSON")
                    : 0;
        });
    }

    public int signOut(Call call, String handle, String host) {
        return act(handle, host, Use.ENDING, live -> {
            sessions.end(live.session().id(), "SIGNED_OUT", clock.instant());
            return revoked(call, live, 1, "SIGNED_OUT");
        });
    }

    public int signOutEverywhere(Call call, String handle, String host) {
        return act(
                handle,
                host,
                Use.ENDING,
                live -> revoked(
                        call,
                        live,
                        sessions.endAll(live.subject().id(), null, "GLOBAL_SIGN_OUT", clock.instant()),
                        "GLOBAL_SIGN_OUT"));
    }

    private int revoked(Call call, Live live, int count, String reason) {
        Subjects.Subject subject = live.subject();
        long version = subjects.change(subject.id(), subject.state());
        records.fact(
                call,
                live.epoch(),
                "SessionsRevoked",
                subject.id(),
                version,
                Map.of("reason", reason, "count", Integer.toString(count)));
        records.done(call, live.epoch(), subject.realmId(), subject.id(), "sessions.end", reason);
        return count;
    }

    <T> T act(String handle, String host, Use use, java.util.function.Function<Live, T> work) {
        epochs.requireOpen();
        String name = host == null ? null : host.toLowerCase(java.util.Locale.ROOT);
        Optional<BookAccess> access = name == null || use == Use.ENDING ? Optional.empty() : directory.resolve(name);
        // Why a session that still exists opens nothing here; without one the session is not valid.
        Problem[] why = new Problem[1];
        Optional<T> result =
                transaction.call(() -> find(handle == null ? null : Digests.sha256Hex(handle), name, access, use, why)
                        .map(work));
        return result.orElseThrow(() -> why[0] == null ? Refusals.session() : why[0]);
    }

    /** A recent authentication, and with a second factor one that used it. */
    void requireRecent(Live live, Assurance needed) {
        requireRecent(live.session(), live.audience(), needed);
    }

    void requireRecent(Sessions.Session session, Audience audience, Assurance needed) {
        Instant since = clock.instant().minus(audience.recent());
        if (!session.authenticatedAt().isAfter(since) || session.assurance().ordinal() < needed.ordinal()) {
            throw Refusals.stepUp();
        }
    }

    /**
     * The live session of a handle within the open transaction, ending it when a limit, the state of the subject or the
     * binding of its host says so.
     */
    Optional<Live> authenticate(String handle, String host, Optional<BookAccess> access) {
        return find(handle == null ? null : Digests.sha256Hex(handle), host, access, Use.NORMAL);
    }

    Optional<Live> authenticateDigest(String digest, String host, Optional<BookAccess> access) {
        return find(digest, host, access, Use.NORMAL);
    }

    private Optional<Live> find(String digest, String host, Optional<BookAccess> access, Use use) {
        return find(digest, host, access, use, new Problem[1]);
    }

    private Optional<Live> find(String digest, String host, Optional<BookAccess> access, Use use, Problem[] why) {
        long epoch = epochs.admit();
        if (digest == null) {
            return Optional.empty();
        }
        Optional<Sessions.Session> found = sessions.find(digest);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        // Subject before session, as every command takes them; then the session is read again.
        Subjects.Subject subject = subjects.lock(found.get().subjectId()).orElseThrow();
        Sessions.Session session = sessions.find(digest).orElse(null);
        if (session == null || session.ended() || session.epoch() != epoch || !Objects.equals(session.host(), host)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Duration idle = Duration.ofSeconds(session.idleSeconds());
        Instant expiresAt = session.expiresAt();
        String end = null;
        if (session.host() != null && use != Use.ENDING) {
            BookAccess book = access.orElse(null);
            if (book == null || !book.domainId().equals(session.domainId())) {
                end = "BINDING_ENDED";
            } else if (book.policy() == null) {
                why[0] = Refusals.policyUnresolved();
                return Optional.empty();
            } else {
                // Policy only shortens, also for a session that is already open.
                idle = min(idle, book.policy().idle());
                Instant limit = session.createdAt().plus(book.policy().absolute());
                expiresAt = limit.isBefore(expiresAt) ? limit : expiresAt;
            }
        }
        if (end == null && subject.state() != SubjectState.ACTIVE) {
            end = "SUBJECT_NOT_ACTIVE";
        }
        if (end == null && !now.isBefore(expiresAt)) {
            end = "ABSOLUTE_LIMIT";
        }
        if (end == null && !now.isBefore(session.lastActivityAt().plus(idle))) {
            end = "IDLE";
        }
        if (end != null) {
            sessions.end(session.id(), end, now);
            return Optional.empty();
        }
        if (use != Use.ENDING) {
            // A restricted session, and one below what the book now requires, opens nothing else.
            boolean below = session.assurance() == Assurance.L1
                    && access.map(book -> book.secondFactorRequired()).orElse(false);
            if (use == Use.NORMAL && (session.restricted() || below)) {
                why[0] = Refusals.enrolment();
                return Optional.empty();
            }
        }
        return Optional.of(new Live(session, subject, epoch, idle, expiresAt, access));
    }

    /** A new session with the handle that the caller will receive. */
    Sessions.Session open(
            Place place,
            Subjects.Subject subject,
            Assurance assurance,
            boolean restricted,
            long epoch,
            String handle,
            Instant provenAt) {
        Instant now = clock.instant();
        Audience audience = place.audience();
        Duration idle = audience.idle();
        Duration absolute = audience.absolute();
        if (place.access() != null) {
            idle = min(idle, place.access().policy().idle());
            absolute = min(absolute, place.access().policy().absolute());
        }
        Sessions.Session session = new Sessions.Session(
                UUID.randomUUID(),
                subject.id(),
                subject.realmId(),
                place.host(),
                place.access() == null ? null : place.access().domainId(),
                assurance,
                provenAt,
                now,
                now,
                Math.toIntExact(idle.toSeconds()),
                now.plus(absolute),
                epoch,
                false,
                restricted);
        sessions.create(session, Digests.sha256Hex(handle));
        return session;
    }

    private static Duration min(Duration one, Duration other) {
        return one.compareTo(other) <= 0 ? one : other;
    }
}
