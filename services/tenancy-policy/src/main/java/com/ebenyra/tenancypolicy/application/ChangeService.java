package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import java.util.List;
import java.util.UUID;

/** The second person of a two-person change. */
public class ChangeService {

    private final Commands commands;
    private final Records records;
    private final TransactionContext context;
    private final RequesterAuthority authority;
    private final AdministratorDirectory administrators;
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
            OrganizationService organization,
            BookService books,
            PolicyService policies,
            DomainService domains) {
        this.commands = commands;
        this.records = records;
        this.context = context;
        this.authority = authority;
        this.administrators = administrators;
        this.organization = organization;
        this.books = books;
        this.policies = policies;
        this.domains = domains;
    }

    /** What an approver sees: the content whose digest they approve. */
    public ChangeRequest get(Principal actor, UUID changeId) {
        ChangeRequest change = find(changeId);
        if (!actor.permissions().contains(Principal.APPROVE)
                && !actor.permissions().contains(change.action().permission())) {
            throw Problem.forbidden();
        }
        requireScope(actor, change);
        return change;
    }

    public Answer decide(Command command, UUID changeId, String digest, boolean approve) {
        command.actor().require(Principal.APPROVE);
        ChangeRequest seen = find(changeId);
        requireScope(command.actor(), seen);
        // Both questions are asked outside any transaction; their age is judged inside.
        RequesterAuthority.Answer requester = approve
                ? authority.ask(seen.requester(), seen.action().permission(), seen.tenantId(), seen.bookId())
                : null;
        AdministratorDirectory.Count count = approve && seen.action() == ChangeAction.BOOK_ACTIVATION
                ? administrators.usable(seen.tenantId())
                : null;
        List<Object> fields = List.of("change.decision", changeId, "" + digest, approve);
        return commands.run(command, seen.tenantId(), fields, () -> {
            ChangeRequest change = records.lockChange(changeId).orElseThrow(Problem::notFound);
            if (!"PENDING".equals(change.state())) {
                throw Problem.conflict("CHANGE_DECIDED", "The change was already decided");
            }
            if (change.epoch() != context.epochs().security()) {
                throw Problem.conflict("CHANGE_VOID", "The change was requested before the security epoch changed");
            }
            if (!context.now().isBefore(change.expiresAt())) {
                throw Problem.conflict("CHANGE_EXPIRED", "The request has expired");
            }
            if (!change.digest().equals(digest)) {
                throw Problem.conflict("CONTENT_CHANGED", "The digest is not that of the requested content");
            }
            if (change.requester().equals(command.actor().name())) {
                throw Problem.conflict("SAME_PRINCIPAL", "Nobody decides on their own request");
            }
            Answer applied = null;
            if (approve) {
                requireAuthorized(requester);
                applied = apply(command, change, count);
            }
            records.decide(change, approve, command.actor().name(), command.reason());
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

    private ChangeRequest find(UUID changeId) {
        return commands.read(null, () -> records.change(changeId)).orElseThrow(Problem::notFound);
    }

    private static void requireScope(Principal actor, ChangeRequest change) {
        boolean platformChange = change.tenantId() == null
                || change.action() == ChangeAction.TENANT_REACTIVATION
                || change.action() == ChangeAction.TENANT_CLOSURE;
        // Out of scope is answered as unknown, whatever is missing.
        if (platformChange && !actor.permissions().contains(Principal.PLATFORM)) {
            throw Problem.notFound();
        }
        if (change.bookId() != null && change.action() != ChangeAction.BOOK_OPERATOR) {
            actor.requireBook(change.tenantId(), change.bookId());
        } else if (change.tenantId() != null) {
            actor.requireTenant(change.tenantId());
        }
    }
}
