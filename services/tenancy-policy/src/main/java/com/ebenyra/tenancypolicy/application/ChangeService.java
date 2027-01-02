package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import com.ebenyra.tenancypolicy.application.port.OperatorChangeEffects;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.Principal;
import java.util.List;
import java.util.UUID;

/** The second person of a two-person change. */
public class ChangeService {

    private final Commands commands;
    private final Records records;
    private final TransactionContext context;
    private final RequesterAuthority authority;
    private final AdministratorDirectory administrators;
    private final OperatorChangeEffects effects;
    private final OrganizationService organization;
    private final BookService books;
    private final PolicyService policies;
    private final DomainService domains;

    public ChangeService(
            Commands commands,
            Records records,
            TransactionContext context,
            RequesterAuthority authority,
            AdministratorDirectory administrators,
            OperatorChangeEffects effects,
            OrganizationService organization,
            BookService books,
            PolicyService policies,
            DomainService domains) {
        this.commands = commands;
        this.records = records;
        this.context = context;
        this.authority = authority;
        this.administrators = administrators;
        this.effects = effects;
        this.organization = organization;
        this.books = books;
        this.policies = policies;
        this.domains = domains;
    }

    /** What an approver sees: the content whose digest they approve. */
    public ChangeRequest get(Principal actor, UUID changeId) {
        ChangeRequest change = find(changeId);
        requireReader(actor, change);
        requireScope(actor, change);
        return change;
    }

    /**
     * The one scope that reading or deciding a change takes. The boundary compares the scope of its context with it; a
     * change out of scope is answered as unknown, whatever is missing.
     */
    public Needed scopeOf(Principal actor, UUID changeId) {
        ChangeRequest change = find(changeId);
        requireScope(actor, change);
        return new Needed(actor.kind(), actor.tenantId(), actor.bookId());
    }

    public record Needed(Principal.Kind kind, UUID tenantId, UUID bookId) {}

    public Answer decide(Command command, UUID changeId, String digest, boolean approve) {
        command.actor().require(Principal.APPROVE);
        ChangeRequest seen = find(changeId);
        requireScope(command.actor(), seen);
        // Every question of another service is asked outside any transaction; its age is judged inside.
        Asked asked = approve ? ask(seen) : null;
        List<Object> fields = List.of("change.decision", changeId, "" + digest, approve);
        return commands.run(command, seen.tenantId(), fields, () -> {
            ChangeRequest change = records.lockChange(changeId).orElseThrow(Problem::notFound);
            if (!"PENDING".equals(change.state())) {
                throw Problem.conflict("CHANGE_DECIDED", "The change was already decided");
            }
            if (change.epoch() != context.epochs().security() || change.requesterScope() == null) {
                throw Problem.conflict("CHANGE_VOID", "The change was requested before the security epoch changed");
            }
            if (!context.now().isBefore(change.expiresAt())) {
                throw Problem.conflict("CHANGE_EXPIRED", "The request has expired");
            }
            if (!change.digest().equals(digest)) {
                throw Problem.conflict("CONTENT_CHANGED", "The digest is not that of the requested content");
            }
            // One person must not be two: a platform identifier and a tenant reference cannot be compared.
            if (platform(change.requesterScope()) != (command.actor().kind() == Principal.Kind.PLATFORM)) {
                throw Problem.conflict("PRINCIPAL_NAMESPACE", "Requester and approver are named differently");
            }
            if (change.requester().equals(command.actor().name())) {
                throw Problem.conflict("SAME_PRINCIPAL", "Nobody decides on their own request");
            }
            Answer applied = null;
            UUID requesterDecision = null;
            if (approve) {
                requireAuthorized(asked.requester());
                requesterDecision = asked.requester().decisionId();
                if (change.action() == ChangeAction.BOOK_OPERATOR) {
                    requireCompatible(asked.effects());
                }
                applied = apply(command, change, asked.count());
            }
            records.decide(change, approve, command.actor(), command.reason(), requesterDecision);
            var body = Answer.map("changeId", changeId, "state", approve ? "APPROVED" : "REJECTED");
            if (applied != null) {
                applied.body().forEach(body::putIfAbsent);
                // The state of the changed record, under its own name.
                if (applied.body().containsKey("state")) {
                    body.put("targetState", applied.body().get("state"));
                }
            }
            return new Answer(false, body);
        });
    }

    private record Asked(
            RequesterAuthority.Answer requester,
            AdministratorDirectory.Count count,
            OperatorChangeEffects.Answer effects) {}

    private Asked ask(ChangeRequest seen) {
        if (seen.requesterScope() == null) {
            return new Asked(null, null, null);
        }
        boolean book = "BOOK".equals(seen.requesterScope());
        RequesterAuthority.Answer requester = authority.ask(
                seen.requester(),
                seen.action().permission(),
                seen.requesterScope(),
                platform(seen.requesterScope()) ? null : seen.tenantId(),
                book ? seen.bookId() : null);
        AdministratorDirectory.Count count = seen.action() == ChangeAction.BOOK_ACTIVATION
                ? administrators.usable(seen.tenantId(), seen.requester())
                : null;
        OperatorChangeEffects.Answer effect = seen.action() == ChangeAction.BOOK_OPERATOR
                ? effects.ask(
                        seen.tenantId(),
                        seen.bookId(),
                        UUID.fromString(seen.content().get("operatorId")))
                : null;
        return new Asked(requester, count, effect);
    }

    private static boolean platform(String scopeKind) {
        return "PLATFORM".equals(scopeKind);
    }

    private Answer apply(Command command, ChangeRequest change, AdministratorDirectory.Count count) {
        return switch (change.action()) {
            case TENANT_REACTIVATION, TENANT_CLOSURE -> organization.applyTenant(command, change);
            case OPERATOR_REACTIVATION -> organization.applyOperator(command, change);
            case BOOK_OPERATOR, BOOK_JURISDICTION, BOOK_PRODUCTS, BOOK_REALM, BOOK_ACTIVATION, BOOK_CLOSURE ->
                books.apply(command, change, count);
            case DOMAIN_RELEASE -> domains.applyRelease(command, change);
            case POLICY_PUBLICATION -> policies.applyPublication(command, change);
        };
    }

    private static void requireAuthorized(RequesterAuthority.Answer answer) {
        boolean stale = System.nanoTime() - answer.sentAtNanos() > BookService.ANSWER_LIFE_NANOS;
        if (stale || answer.decision() == RequesterAuthority.Decision.UNKNOWN) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "AUTHORITY_UNAVAILABLE", "The requester cannot be confirmed", true);
        }
        if (answer.decision() != RequesterAuthority.Decision.AUTHORIZED) {
            throw Problem.conflict("REQUESTER_NOT_AUTHORIZED", "The requester may no longer request this");
        }
    }

    private static void requireCompatible(OperatorChangeEffects.Answer answer) {
        boolean stale = System.nanoTime() - answer.sentAtNanos() > BookService.ANSWER_LIFE_NANOS;
        if (stale || answer.effect() == OperatorChangeEffects.Effect.UNKNOWN) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "AUTHORITY_UNAVAILABLE", "The grants of the operator are unknown", true);
        }
        if (answer.effect() != OperatorChangeEffects.Effect.PERMITTED) {
            throw Problem.conflict("INCOMPATIBLE_GRANT", "The change would give a person an incompatible pair");
        }
    }

    private static void requireReader(Principal actor, ChangeRequest change) {
        if (!actor.permissions().contains("tenancy:policy.read")
                && !actor.permissions().contains(Principal.APPROVE)
                && !actor.permissions().contains(change.action().permission())) {
            throw Problem.forbidden();
        }
    }

    private ChangeRequest find(UUID changeId) {
        return commands.read(null, () -> records.change(changeId)).orElseThrow(Problem::notFound);
    }

    /** The exact scope kind of a change: platform, its tenant, or its book. */
    private static void requireScope(Principal actor, ChangeRequest change) {
        if (change.tenantId() == null
                || change.action() == ChangeAction.TENANT_REACTIVATION
                || change.action() == ChangeAction.TENANT_CLOSURE) {
            actor.requirePlatform();
        } else if (change.bookId() != null && change.action() != ChangeAction.BOOK_OPERATOR) {
            actor.requireBook(change.tenantId(), change.bookId());
        } else {
            actor.requireTenant(change.tenantId());
        }
    }
}
