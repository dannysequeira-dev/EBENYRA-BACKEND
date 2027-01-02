package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.identity.application.port.DecisionSeal;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.PlayerAccounts;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.Holdings;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.ScopeKind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * The evaluation of a request into a delegated context (contracts/identity.md, "Evaluation"). The clock is read before
 * the first authoritative read and that time is {@code iat}: a slow evaluation shortens the use of a context and never
 * lengthens a revocation. Everything is read in one consistent snapshot without locking the subject; the decision is
 * written afterwards, and the context is signed last.
 */
public class Evaluations {

    private static final String PUBLIC_READ = "experience:read";
    private static final Duration ACTIVITY_GRAIN = Duration.ofMinutes(1);
    private static final Duration CRITICAL_RECENT = Duration.ofMinutes(5);
    /** What still works where nobody confirmed the tenant or book since the epoch changed: taking away only. */
    private static final Set<String> PROTECTIVE = Set.of("board:withdraw", "trading:protect", "tenancy:book.suspend");
    /**
     * What it takes to confirm a book again (ADR-032): the attestation of its rollout in the new epoch, the activation
     * and the second person. Without these none ever is.
     */
    static final Set<String> CONFIRMING =
            Set.of("tenancy:book.rollout", "tenancy:book.activate", "tenancy:change.approve");

    private static final Pattern OPERATION = Pattern.compile("[a-z0-9]+([.-][a-z0-9]+){1,7}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> ACCOUNT_BOUND =
            Set.of("account:self.read", "account:self.update", "account:self.protect", "account:self.close");

    public record Request(
            String handle,
            String host,
            String target,
            List<String> required,
            List<String> optional,
            String scopeKind,
            UUID tenantId,
            UUID bookId,
            String accessClass,
            String operation,
            String operationKey,
            String requestHash,
            Boolean activity) {
        public Request {
            required = required == null ? List.of() : List.copyOf(required);
            optional = optional == null ? List.of() : List.copyOf(optional);
        }
    }

    public record Issued(String context, UUID decisionId, long expiresAt, List<String> permissions) {
        public Issued {
            permissions = List.copyOf(permissions);
        }
    }

    private record Refusal(String reason, Problem problem) {}

    private record Looked(UUID subjectId, PlayerAccounts.Lookup lookup) {}

    /** What the snapshot found. */
    private record Finding(
            Sessions.Session session,
            Subjects.Subject subject,
            Audience audience,
            long epoch,
            long grantVersion,
            Set<String> permitted,
            UUID accountId,
            Refusal refusal,
            boolean endSession,
            String endReason) {}

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Authorization authorization;
    private final Access access;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Journal journal;
    private final Attempts attempts;
    private final PlayerAccounts accounts;
    private final ContextSigner signer;
    private final Clock clock;
    private final Map<String, Map<String, Set<String>>> presenters;
    private final int readSample;
    private final DecisionSeal seal;
    private final AtomicLong reads = new AtomicLong();

    /** @param presenters for each workload, the permissions that it may ask for each target service */
    public Evaluations(
            UnitOfWork transaction,
            EpochGate epochs,
            Authorization authorization,
            Access access,
            Subjects subjects,
            Sessions sessions,
            Journal journal,
            Attempts attempts,
            PlayerAccounts accounts,
            ContextSigner signer,
            Clock clock,
            Map<String, Map<String, Set<String>>> presenters,
            int readSample,
            DecisionSeal seal) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.authorization = authorization;
        this.access = access;
        this.subjects = subjects;
        this.sessions = sessions;
        this.journal = journal;
        this.attempts = attempts;
        this.accounts = accounts;
        this.signer = signer;
        this.clock = clock;
        this.presenters = Map.copyOf(presenters);
        this.readSample = readSample;
        this.seal = seal;
    }

    public Issued evaluate(Call call, Request request) {
        Instant start = clock.instant();
        epochs.requireOpen();
        ScopeKind kind = validate(request);
        if (!signer.available()) {
            throw Refusals.authority();
        }
        Set<String> presentable =
                presenters.getOrDefault(call.presenter(), Map.of()).getOrDefault(request.target(), Set.of());
        if (!presentable.containsAll(request.required()) || !presentable.containsAll(request.optional())) {
            count("EVALUATION_PRESENTER");
            throw Problem.forbidden();
        }
        if (request.handle() == null) {
            return anonymous(call, request, kind, start);
        }
        // S03 is asked outside any transaction: first who the player is, then the account, then everything again.
        Looked looked = lookUp(request);
        Optional<Finding> found = transaction.snapshot(() -> find(request, kind, start, looked));
        if (found.isEmpty()) {
            count("EVALUATION_SESSION");
            throw Refusals.session();
        }
        Finding finding = found.get();
        return finding.refusal() == null
                ? issue(call, request, kind, finding, start)
                : refuse(call, request, kind, finding, start);
    }

    /**
     * A read without a session: only public browsing of the book of the host, and only where the policy of that book
     * allows it (D012-16). Everything else is an answer to a person who is not signed in.
     */
    private Issued anonymous(Call call, Request request, ScopeKind kind, Instant start) {
        boolean publicRead = !"MUTATE".equals(request.accessClass())
                && kind == ScopeKind.BOOK
                && request.host() != null
                && request.required().equals(List.of(PUBLIC_READ))
                && request.optional().isEmpty();
        Optional<Long> version = publicRead ? transaction.snapshot(() -> browsable(request)) : Optional.empty();
        if (version.isEmpty()) {
            count("EVALUATION_SESSION");
            throw Refusals.session();
        }
        UUID decisionId = UUID.randomUUID();
        UUID contextId = UUID.randomUUID();
        if (reads.getAndIncrement() % readSample == 0) {
            transaction.run(() -> access.record(new Access.Decision(
                    decisionId,
                    start,
                    "EVALUATION",
                    call.presenter(),
                    request.target(),
                    null,
                    null,
                    kind.name(),
                    request.tenantId(),
                    request.bookId(),
                    request.accessClass(),
                    PUBLIC_READ,
                    "PERMITTED",
                    null,
                    0L,
                    version.get(),
                    contextId,
                    null,
                    null,
                    null,
                    call.correlation())));
        }
        long issuedAt = start.getEpochSecond();
        String signed = signer.sign(new ContextSigner.Claims(
                request.target(),
                call.presenter(),
                "ANONYMOUS",
                "anonymous",
                null,
                "READ",
                Set.of(PUBLIC_READ),
                kind,
                request.tenantId(),
                request.bookId(),
                null,
                null,
                null,
                decisionId,
                0,
                version.get(),
                issuedAt,
                issuedAt + 30,
                contextId,
                null,
                null,
                null));
        return new Issued(signed, decisionId, issuedAt + 30, List.of(PUBLIC_READ));
    }

    /** The present security epoch, if the host, the named book and its policy allow browsing without a session. */
    private Optional<Long> browsable(Request request) {
        Permission permission = access.catalog(List.of(PUBLIC_READ)).get(PUBLIC_READ);
        return authorization
                .book(request.host().toLowerCase(java.util.Locale.ROOT))
                .filter(book -> book.bookId().equals(request.bookId())
                        && book.tenantId().equals(request.tenantId())
                        && book.policy() != null
                        && book.policy().publicBrowsing()
                        && permission != null
                        && permission.states().contains(book.usableState()))
                .map(book -> journal.epochs().security());
    }

    private Looked lookUp(Request request) {
        boolean accountBound = request.required().stream().anyMatch(ACCOUNT_BOUND::contains)
                || request.optional().stream().anyMatch(ACCOUNT_BOUND::contains);
        if (!accountBound || request.tenantId() == null || request.bookId() == null) {
            return null;
        }
        Optional<UUID> player = transaction.snapshot(() -> session(request)
                .filter(session -> Authorization.audience(session) == Audience.PLAYER)
                .map(Sessions.Session::subjectId));
        return player.map(
                        subject -> new Looked(subject, accounts.account(request.tenantId(), request.bookId(), subject)))
                .orElse(null);
    }

    private Optional<Sessions.Session> session(Request request) {
        if (request.handle() == null) {
            return Optional.empty();
        }
        String host = request.host() == null ? null : request.host().toLowerCase(java.util.Locale.ROOT);
        return sessions.find(Digests.sha256Hex(request.handle())).filter(found -> Objects.equals(found.host(), host));
    }

    private static ScopeKind validate(Request request) {
        boolean mutate = "MUTATE".equals(request.accessClass());
        ScopeKind kind = null;
        for (ScopeKind candidate : ScopeKind.values()) {
            kind = candidate.name().equals(request.scopeKind()) ? candidate : kind;
        }
        List<String> asked = new ArrayList<>(request.required());
        asked.addAll(request.optional());
        boolean shape = kind != null
                && request.target() != null
                && (mutate || "READ".equals(request.accessClass()))
                && !request.required().isEmpty()
                && asked.size() <= 16
                && new HashSet<>(asked).size() == asked.size()
                && (kind == ScopeKind.PLATFORM) == (request.tenantId() == null)
                && (kind == ScopeKind.BOOK) == (request.bookId() != null);
        // A change without its binding is refused (F012-01), and a read carries none.
        boolean binding = mutate
                ? request.operation() != null
                        && OPERATION.matcher(request.operation()).matches()
                        && request.operationKey() != null
                        && !request.operationKey().isEmpty()
                        && request.operationKey().length() <= 128
                        && request.requestHash() != null
                        && HASH.matcher(request.requestHash()).matches()
                : request.operation() == null && request.operationKey() == null && request.requestHash() == null;
        if (!shape || !binding) {
            throw Problem.invalid("EVALUATION_INVALID", "The evaluation request is not valid");
        }
        return kind;
    }

    private Optional<Finding> find(Request request, ScopeKind kind, Instant now, Looked looked) {
        Optional<Sessions.Session> session = session(request);
        if (session.isEmpty()) {
            return Optional.empty();
        }
        Subjects.Subject subject = subjects.find(session.get().subjectId()).orElseThrow();
        long epoch = journal.epochs().security();
        Authorization.Liveness liveness = authorization.liveness(session.get(), subject, epoch, now);
        if (liveness.end() != null) {
            return Optional.of(new Finding(
                    session.get(),
                    subject,
                    Authorization.audience(session.get()),
                    epoch,
                    0,
                    Set.of(),
                    null,
                    new Refusal(liveness.end(), Refusals.ended(liveness.end())),
                    liveness.endsIt(),
                    liveness.end()));
        }
        return Optional.of(judge(request, kind, now, session.get(), subject, epoch, liveness, looked));
    }

    /** Steps 3 to 9. */
    private Finding judge(
            Request request,
            ScopeKind kind,
            Instant now,
            Sessions.Session session,
            Subjects.Subject subject,
            long epoch,
            Authorization.Liveness liveness,
            Looked looked) {
        Audience audience = Authorization.audience(session);
        List<String> asked = new ArrayList<>(request.required());
        asked.addAll(request.optional());
        Map<String, Permission> catalog = access.catalog(asked);
        Optional<Authorization.Resolved> scope = authorization.resolve(kind, request.tenantId(), request.bookId());
        Holdings holdings = audience == Audience.STAFF ? authorization.holdings(subject.id(), now, epoch) : null;
        Assurance enrolled = authorization.enrolled(subject.id());
        Set<String> permitted = new LinkedHashSet<>();
        UUID accountId = null;
        Refusal refusal = null;
        for (String name : asked) {
            Refusal denied;
            Permission permission = catalog.get(name);
            if (permission == null || !permission.audiences().contains(audience.name())) {
                denied = forbidden(permission == null ? "PERMISSION_UNKNOWN" : "AUDIENCE");
            } else if ("READ".equals(request.accessClass()) && permission.writes()) {
                denied = forbidden("CLASS");
            } else if (!permission.scopeKinds().contains(kind)) {
                denied = forbidden("SCOPE_KIND");
            } else if (scope.isEmpty()) {
                denied = unseen("SCOPE_UNKNOWN");
            } else if (audience == Audience.PLAYER) {
                denied = player(permission, scope.get(), subject, liveness);
            } else {
                denied = staff(permission, scope.get(), session, holdings, enrolled);
            }
            if (denied == null) {
                denied = assurance(permission, session, audience, enrolled, now);
            }
            if (denied == null && ACCOUNT_BOUND.contains(name)) {
                // An answer about another subject than the one of this snapshot is no answer.
                PlayerAccounts.Lookup lookup =
                        looked != null && looked.subjectId().equals(subject.id()) ? looked.lookup() : null;
                if (lookup == null || lookup.status() == PlayerAccounts.Status.UNAVAILABLE) {
                    denied = unavailable();
                } else if (lookup.status() == PlayerAccounts.Status.NONE) {
                    denied = forbidden("NO_ACCOUNT");
                } else {
                    accountId = lookup.accountId();
                }
            }
            if (denied == null) {
                permitted.add(name);
            } else if (refusal == null && request.required().contains(name)) {
                refusal = denied;
            }
        }
        long version = audience == Audience.STAFF ? access.version(request.tenantId()) : 0;
        return new Finding(session, subject, audience, epoch, version, permitted, accountId, refusal, false, null);
    }

    /** Fixed self-service, for the book of the host, in the own realm. */
    private static Refusal player(
            Permission permission,
            Authorization.Resolved scope,
            Subjects.Subject subject,
            Authorization.Liveness liveness) {
        boolean ownBook = subject.realmId().equals(scope.realmId())
                && liveness.access()
                        .map(book -> book.bookId().equals(scope.target().bookId()))
                        .orElse(false);
        if (!ownBook) {
            return unseen("PLAYER_SCOPE");
        }
        return permission.states().contains(scope.usableState()) ? null : forbidden("STATE");
    }

    private static Refusal staff(
            Permission permission,
            Authorization.Resolved scope,
            Sessions.Session session,
            Holdings holdings,
            Assurance enrolled) {
        if (!holdings.knows(scope.target())) {
            return unseen("NO_GRANT_IN_SCOPE");
        }
        if (scope.usableState() != null && !permission.states().contains(scope.usableState())) {
            return forbidden("STATE");
        }
        if (!scope.confirmed() && !PROTECTIVE.contains(permission.name()) && !CONFIRMING.contains(permission.name())) {
            return forbidden("UNCONFIRMED_SCOPE");
        }
        Holdings.Holding holding = holdings.of(permission, scope.target());
        if (holding != Holdings.Holding.HELD) {
            return forbidden(holding.name());
        }
        // No staff permission without a second factor, also for a session opened before it was removed.
        return enrolled == Assurance.L1 || session.assurance() == Assurance.L1 ? forbidden("MFA") : null;
    }

    private static Refusal assurance(
            Permission permission, Sessions.Session session, Audience audience, Assurance enrolled, Instant now) {
        boolean met = switch (permission.risk()) {
            case READ, NORMAL -> true;
            case SENSITIVE -> session.authenticatedAt().isAfter(now.minus(audience.recent()));
            case CRITICAL ->
                session.authenticatedAt().isAfter(now.minus(CRITICAL_RECENT))
                        && session.assurance().ordinal() >= Math.max(enrolled.ordinal(), Assurance.L2.ordinal());
        };
        return met ? null : new Refusal("STEP_UP", Refusals.stepUp());
    }

    private static Refusal forbidden(String reason) {
        return new Refusal(reason, Problem.forbidden());
    }

    private static Refusal unavailable() {
        return new Refusal(
                "ACCOUNT_UNAVAILABLE",
                new Problem(ErrorKind.UNAVAILABLE, "ACCOUNT_UNAVAILABLE", "The account cannot be read", true));
    }

    private static Refusal unseen(String reason) {
        return new Refusal(reason, Problem.notFound());
    }

    private Issued refuse(Call call, Request request, ScopeKind kind, Finding finding, Instant now) {
        transaction.run(() -> {
            if (finding.endSession()) {
                // Conditional: a renewal between the snapshot and here keeps the session.
                sessions.endIfIdleSince(
                        finding.session().id(), finding.session().lastActivityAt(), finding.endReason(), now);
            }
            access.record(decision(
                    UUID.randomUUID(),
                    call,
                    request,
                    kind,
                    finding,
                    now,
                    "REFUSED",
                    finding.refusal().reason(),
                    null,
                    seal.seal(request.requestHash())));
        });
        throw finding.refusal().problem();
    }

    private Issued issue(Call call, Request request, ScopeKind kind, Finding finding, Instant start) {
        boolean mutate = "MUTATE".equals(request.accessClass());
        UUID decisionId = UUID.randomUUID();
        UUID contextId = UUID.randomUUID();
        // A staff principal is named by its references outside platform scope (F012-08).
        boolean referenced = finding.audience() == Audience.STAFF && kind != ScopeKind.PLATFORM;
        UUID[] refs = new UUID[2];
        transaction.run(() -> {
            Sessions.Session session = finding.session();
            if (referenced) {
                refs[0] = access.actorRef(request.tenantId(), finding.subject().id());
                refs[1] = access.sessionRef(request.tenantId(), session.id());
            }
            if (Boolean.TRUE.equals(request.activity())
                    && !start.isBefore(session.lastActivityAt().plus(ACTIVITY_GRAIN))) {
                sessions.touch(session.id(), start);
            }
            if (mutate || reads.getAndIncrement() % readSample == 0) {
                access.record(decision(
                        decisionId,
                        call,
                        request,
                        kind,
                        finding,
                        start,
                        "PERMITTED",
                        null,
                        contextId,
                        seal.seal(request.requestHash())));
            }
        });
        long issuedAt = start.getEpochSecond();
        long expiresAt = issuedAt + (mutate ? 10 : 30);
        String signed = signer.sign(new ContextSigner.Claims(
                request.target(),
                call.presenter(),
                finding.audience().name(),
                (referenced ? refs[0] : finding.subject().id()).toString(),
                referenced ? refs[1] : finding.session().id(),
                request.accessClass(),
                finding.permitted(),
                kind,
                request.tenantId(),
                request.bookId(),
                finding.accountId(),
                finding.session().assurance().name(),
                finding.session().authenticatedAt().getEpochSecond(),
                decisionId,
                finding.grantVersion(),
                finding.epoch(),
                issuedAt,
                expiresAt,
                contextId,
                request.operation(),
                request.operationKey(),
                request.requestHash()));
        return new Issued(
                signed,
                decisionId,
                expiresAt,
                finding.permitted().stream().sorted().toList());
    }

    private static Access.Decision decision(
            UUID id,
            Call call,
            Request request,
            ScopeKind kind,
            Finding finding,
            Instant at,
            String outcome,
            String reason,
            UUID contextId,
            String sealedHash) {
        List<String> asked = new ArrayList<>(request.required());
        asked.addAll(request.optional());
        return new Access.Decision(
                id,
                at,
                "EVALUATION",
                call.presenter(),
                request.target(),
                finding.subject().id(),
                finding.session().id(),
                kind.name(),
                request.tenantId(),
                request.bookId(),
                request.accessClass(),
                String.join(",", "PERMITTED".equals(outcome) ? finding.permitted() : asked),
                outcome,
                reason,
                finding.grantVersion(),
                finding.epoch(),
                contextId,
                request.operation(),
                request.operationKey(),
                sealedHash,
                call.correlation());
    }

    /** A refusal without a known subject is counted by minute, never written one by one. */
    private void count(String reason) {
        transaction.run(() -> attempts.countRefusal(reason, clock.instant()));
    }
}
