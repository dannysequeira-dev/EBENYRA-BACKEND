package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.Holdings;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.ScopeKind;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Standing authority and session checks (contracts/delegated-context.md). DENIED is a decision on fresh data only;
 * whatever cannot be decided is UNKNOWN. A workload asks about its own permissions only.
 */
public class StandingAuthority {

    private static final int MAX_ITEMS = 200;

    public enum Status {
        AUTHORIZED,
        DENIED,
        UNKNOWN
    }

    /**
     * @param scopeKind stated by the asker; anything ambiguous is UNKNOWN
     * @param subject the actor reference for TENANT and BOOK, the subject identifier for PLATFORM
     */
    public record Question(String scopeKind, UUID tenantId, UUID bookId, UUID subject, List<String> permissions) {
        public Question {
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
        }
    }

    /** @param administrators the usable administrators of the tenant, for an answered question of TENANT scope */
    public record Answer(UUID decisionId, Status status, String reason, Integer administrators) {}

    /** @param sessionId the {@code sid} of a context: a session reference for staff outside platform scope */
    public record Item(UUID sessionId, String scopeKind, UUID tenantId, UUID bookId, List<String> permissions) {
        public Item {
            permissions = permissions == null ? List.of() : List.copyOf(permissions);
        }
    }

    public enum Validity {
        VALID,
        INVALID,
        UNKNOWN
    }

    private record Judged(Status status, String reason, UUID subjectId, long epoch) {}

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Authorization authorization;
    private final Access access;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Journal journal;
    private final Clock clock;
    private final Map<String, Set<String>> askers;
    private final Staffing staffing;

    public StandingAuthority(
            UnitOfWork transaction,
            EpochGate epochs,
            Authorization authorization,
            Access access,
            Subjects subjects,
            Sessions sessions,
            Journal journal,
            Clock clock,
            Map<String, Set<String>> askers,
            Staffing staffing) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.authorization = authorization;
        this.access = access;
        this.subjects = subjects;
        this.sessions = sessions;
        this.journal = journal;
        this.clock = clock;
        this.askers = Map.copyOf(askers);
        this.staffing = staffing;
    }

    public Answer ask(Call call, Question question) {
        requireOwn(call, question.permissions());
        UUID decisionId = UUID.randomUUID();
        Instant now = clock.instant();
        Judged judged;
        try {
            epochs.requireOpen();
            judged = transaction.snapshot(() -> judge(question, now));
        } catch (Problem unavailable) {
            if (unavailable.kind() != ErrorKind.UNAVAILABLE) {
                throw unavailable;
            }
            // Closed mode or a stale directory: no decision can be made.
            return new Answer(decisionId, Status.UNKNOWN, unavailable.code(), null);
        }
        Judged decided = judged;
        transaction.run(() -> access.record(new Access.Decision(
                decisionId,
                now,
                "STANDING",
                call.presenter(),
                null,
                decided.subjectId(),
                null,
                question.scopeKind(),
                question.tenantId(),
                question.bookId(),
                null,
                String.join(",", question.permissions()),
                switch (decided.status()) {
                    case AUTHORIZED -> "PERMITTED";
                    case DENIED -> "REFUSED";
                    case UNKNOWN -> "UNKNOWN";
                },
                decided.reason(),
                null,
                decided.epoch(),
                null,
                null,
                null,
                null,
                call.correlation())));
        Integer administrators = null;
        if ("TENANT".equals(question.scopeKind()) && decided.status() != Status.UNKNOWN) {
            administrators = transaction.snapshot(
                    () -> staffing.administrators(question.tenantId()).size());
        }
        return new Answer(decisionId, decided.status(), decided.reason(), administrators);
    }

    private Judged judge(Question question, Instant now) {
        long epoch = journal.epochs().security();
        ScopeKind kind = kind(question.scopeKind(), question.tenantId(), question.bookId());
        Map<String, Permission> catalog = access.catalog(question.permissions());
        if (kind == null
                || question.subject() == null
                || catalog.size() != question.permissions().size()
                || !catalog.values().stream()
                        .allMatch(permission -> permission.scopeKinds().contains(kind))) {
            return new Judged(Status.UNKNOWN, "AMBIGUOUS", null, epoch);
        }
        Optional<UUID> id = kind == ScopeKind.PLATFORM
                ? Optional.of(question.subject())
                : access.subjectOfActor(question.tenantId(), question.subject());
        Optional<Subjects.Subject> subject = id.flatMap(subjects::find)
                .filter(found -> found.realmId().equals(subjects.staffRealm().id()));
        if (subject.isEmpty()) {
            return new Judged(Status.UNKNOWN, "SUBJECT_UNKNOWN", null, epoch);
        }
        UUID subjectId = subject.get().id();
        SubjectState state = subject.get().state();
        if (state == SubjectState.RECOVERY_HOLD) {
            return new Judged(Status.UNKNOWN, "RECOVERY_HOLD", subjectId, epoch);
        }
        if (state != SubjectState.ACTIVE) {
            return new Judged(Status.DENIED, "SUBJECT_" + state.name(), subjectId, epoch);
        }
        if (authorization.enrolled(subjectId) == Assurance.L1) {
            return new Judged(Status.DENIED, "MFA", subjectId, epoch);
        }
        Optional<Authorization.Resolved> scope = authorization.resolve(kind, question.tenantId(), question.bookId());
        if (scope.isEmpty()) {
            return new Judged(Status.DENIED, "SCOPE_UNKNOWN", subjectId, epoch);
        }
        // A tenant or book that the present epoch did not confirm cannot be judged: no answer, not "no".
        // Except for the acts that confirm it.
        if (!scope.get().confirmed() && !Evaluations.CONFIRMING.containsAll(question.permissions())) {
            return new Judged(Status.UNKNOWN, "UNCONFIRMED_SCOPE", subjectId, epoch);
        }
        Holdings holdings = authorization.holdings(subjectId, now, epoch);
        boolean waiting = false;
        for (Permission permission : catalog.values()) {
            if (!permission.audiences().contains(Audience.STAFF.name())) {
                return new Judged(Status.DENIED, "AUDIENCE", subjectId, epoch);
            }
            String usable = scope.get().usableState();
            if (usable != null && !permission.states().contains(usable)) {
                return new Judged(Status.DENIED, "STATE", subjectId, epoch);
            }
            Holdings.Holding holding = holdings.of(permission, scope.get().target());
            if (holding == Holdings.Holding.NOT_HELD || holding == Holdings.Holding.UNCONFIRMED) {
                return new Judged(Status.DENIED, holding.name(), subjectId, epoch);
            }
            waiting = waiting || holding == Holdings.Holding.UNATTESTED;
        }
        return waiting
                ? new Judged(Status.UNKNOWN, "UNATTESTED", subjectId, epoch)
                : new Judged(Status.AUTHORIZED, null, subjectId, epoch);
    }

    /** Null when kind, tenant and book do not state one scope. */
    private static ScopeKind kind(String name, UUID tenantId, UUID bookId) {
        for (ScopeKind kind : ScopeKind.values()) {
            if (kind.name().equals(name)
                    && (kind == ScopeKind.PLATFORM) == (tenantId == null)
                    && (kind == ScopeKind.BOOK) == (bookId != null)) {
                return kind;
            }
        }
        return null;
    }

    /** Which of up to 200 sessions are still valid for their scope, in the order asked. */
    public List<Validity> check(Call call, List<Item> items) {
        if (items == null || items.isEmpty() || items.size() > MAX_ITEMS) {
            throw Problem.invalid("SESSION_CHECK_INVALID", "Between 1 and 200 sessions are asked about");
        }
        items.forEach(item -> requireOwn(call, item.permissions()));
        epochs.requireOpen();
        Instant now = clock.instant();
        return transaction.snapshot(() -> {
            long epoch = journal.epochs().security();
            return items.stream().map(item -> validity(item, now, epoch)).toList();
        });
    }

    private Validity validity(Item item, Instant now, long epoch) {
        ScopeKind kind = kind(item.scopeKind(), item.tenantId(), item.bookId());
        if (kind == null || item.sessionId() == null) {
            return Validity.UNKNOWN;
        }
        try {
            // Outside platform scope staff are named by a reference, and players by the session itself.
            Optional<UUID> referenced = kind == ScopeKind.PLATFORM
                    ? Optional.empty()
                    : access.sessionOfRef(item.tenantId(), item.sessionId());
            Optional<Sessions.Session> session = sessions.byId(referenced.orElse(item.sessionId()));
            if (session.isEmpty()) {
                return Validity.INVALID;
            }
            Audience audience = Authorization.audience(session.get());
            if (audience == Audience.STAFF && kind != ScopeKind.PLATFORM && referenced.isEmpty()) {
                return Validity.INVALID;
            }
            Subjects.Subject subject = subjects.find(session.get().subjectId()).orElseThrow();
            Authorization.Liveness liveness = authorization.liveness(session.get(), subject, epoch, now);
            if (liveness.end() != null) {
                return Validity.INVALID;
            }
            Optional<Authorization.Resolved> scope = authorization.resolve(kind, item.tenantId(), item.bookId());
            if (scope.isPresent() && !scope.get().confirmed()) {
                return Validity.UNKNOWN;
            }
            Map<String, Permission> catalog = access.catalog(item.permissions());
            if (scope.isEmpty() || catalog.size() != item.permissions().size()) {
                return Validity.INVALID;
            }
            Holdings holdings = audience == Audience.STAFF ? authorization.holdings(subject.id(), now, epoch) : null;
            boolean enrolled = authorization.enrolled(subject.id()) != Assurance.L1;
            boolean held = catalog.values().stream().allMatch(permission -> {
                String usable = scope.get().usableState();
                boolean applies = permission.audiences().contains(audience.name())
                        && permission.scopeKinds().contains(kind)
                        && (usable == null || permission.states().contains(usable));
                if (audience == Audience.PLAYER) {
                    return applies
                            && liveness.access()
                                    .map(book -> book.bookId().equals(item.bookId()))
                                    .orElse(false);
                }
                return applies
                        && enrolled
                        && holdings.of(permission, scope.get().target()) == Holdings.Holding.HELD;
            });
            return held ? Validity.VALID : Validity.INVALID;
        } catch (Problem unavailable) {
            if (unavailable.kind() != ErrorKind.UNAVAILABLE) {
                throw unavailable;
            }
            return Validity.UNKNOWN;
        }
    }

    private void requireOwn(Call call, List<String> permissions) {
        if (permissions.isEmpty()
                || !askers.getOrDefault(call.presenter(), Set.of()).containsAll(permissions)) {
            throw Problem.forbidden();
        }
    }
}
