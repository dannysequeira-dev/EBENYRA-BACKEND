package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.BookAccess;
import com.ebenyra.identity.domain.Holdings;
import com.ebenyra.identity.domain.ScopeKind;
import com.ebenyra.identity.domain.SubjectState;
import com.ebenyra.identity.domain.Target;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What evaluation, standing authority and session checks read in the same way. Nothing here locks or writes, so that
 * all of it can run in one snapshot.
 */
public class Authorization {

    /** @param confirmed false for a tenant or book that nobody confirmed in the present security epoch */
    record Resolved(Target target, String usableState, UUID realmId, boolean confirmed) {}

    /**
     * @param end why the session counts no more, or null when it is live
     * @param endsIt whether that reason ends the session for good
     */
    record Liveness(String end, boolean endsIt, Optional<BookAccess> access) {}

    private final Directory directory;
    private final Access access;
    private final Factors factors;
    private final PasskeyStore passkeys;

    public Authorization(Directory directory, Access access, Factors factors, PasskeyStore passkeys) {
        this.directory = directory;
        this.access = access;
        this.factors = factors;
        this.passkeys = passkeys;
    }

    /** The limits of {@link SessionService} judged without ending anything. */
    Liveness liveness(Sessions.Session session, Subjects.Subject subject, long epoch, Instant now) {
        if (session.ended() || session.epoch() != epoch) {
            return new Liveness("SESSION_ENDED", false, Optional.empty());
        }
        Duration idle = Duration.ofSeconds(session.idleSeconds());
        Instant expiresAt = session.expiresAt();
        Optional<BookAccess> book = Optional.empty();
        if (session.host() != null) {
            book = directory.resolve(session.host());
            if (book.isEmpty() || !book.get().domainId().equals(session.domainId())) {
                return new Liveness("BINDING_ENDED", true, book);
            }
            BookAccess.Policy policy = book.get().policy();
            if (policy == null) {
                return new Liveness("POLICY_UNRESOLVED", false, book);
            }
            // Policy only shortens.
            idle = policy.idle().compareTo(idle) < 0 ? policy.idle() : idle;
            Instant limit = session.createdAt().plus(policy.absolute());
            expiresAt = limit.isBefore(expiresAt) ? limit : expiresAt;
        }
        if (subject.state() != SubjectState.ACTIVE) {
            return new Liveness("SUBJECT_NOT_ACTIVE", true, book);
        }
        if (!now.isBefore(expiresAt)) {
            return new Liveness("ABSOLUTE_LIMIT", true, book);
        }
        if (!now.isBefore(session.lastActivityAt().plus(idle))) {
            return new Liveness("IDLE", true, book);
        }
        boolean below = session.assurance() == Assurance.L1
                && book.map(BookAccess::secondFactorRequired).orElse(false);
        return session.restricted() || below
                ? new Liveness("SESSION_RESTRICTED", false, book)
                : new Liveness(null, false, book);
    }

    Optional<BookAccess> book(String host) {
        return directory.resolve(host);
    }

    static Audience audience(Sessions.Session session) {
        return session.host() == null ? Audience.STAFF : Audience.PLAYER;
    }

    /** Empty for a scope that the directory does not know, or a book of another tenant. */
    Optional<Resolved> resolve(ScopeKind kind, UUID tenantId, UUID bookId) {
        return switch (kind) {
            case PLATFORM -> Optional.of(new Resolved(Target.platform(), null, null, true));
            case TENANT ->
                directory
                        .tenantState(tenantId)
                        .map(state -> new Resolved(
                                new Target(kind, tenantId, null, null), state, null, !"UNCONFIRMED".equals(state)));
            case BOOK ->
                directory
                        .book(bookId)
                        .filter(book -> Objects.equals(book.tenantId(), tenantId))
                        .map(book -> new Resolved(
                                new Target(kind, tenantId, bookId, book.operatorId()),
                                book.usableState(),
                                book.realmId(),
                                book.confirmed()));
        };
    }

    Holdings holdings(UUID subjectId, Instant now, long epoch) {
        return new Holdings(access.grants(subjectId), access.restrictions(subjectId), now, epoch);
    }

    /** The highest level that the subject has enrolled; L1 when there is no second factor. */
    Assurance enrolled(UUID subjectId) {
        if (!passkeys.of(subjectId).isEmpty()) {
            return Assurance.L3;
        }
        return factors.confirmed(subjectId).isPresent() ? Assurance.L2 : Assurance.L1;
    }
}
