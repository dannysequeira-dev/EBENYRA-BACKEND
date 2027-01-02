package com.ebenyra.playeraccount.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.RequesterAuthority;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.AccountRules;
import com.ebenyra.playeraccount.domain.Principal;
import com.ebenyra.playeraccount.domain.Restriction;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * What takes two people: lifting a commercial restriction or suspension, reopening, closing for a player, assigning an
 * agent and releasing the hold of a book after a restore. The requester is asked about at S02 when the second person
 * decides, and that answer is at most 10 seconds old inside the transaction.
 */
public class ChangeService {

    public enum Action {
        LIFTING("players:release"),
        REOPENING("players:release"),
        CLOSURE("players:close"),
        AGENT("players:agent.assign"),
        /** Held by no role template: until the owner names the holders, no hold is released. */
        RECOVERY_RELEASE("players:recovery.release");

        private final String permission;

        Action(String permission) {
            this.permission = permission;
        }

        public String permission() {
            return permission;
        }
    }

    private static final Duration LIFE = Duration.ofHours(24);
    private static final long ANSWER_LIFE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final Commands commands;
    private final AccountChanges changes;
    private final AccountStore accounts;
    private final Records records;
    private final TransactionContext context;
    private final RequesterAuthority authority;

    public ChangeService(
            Commands commands,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            TransactionContext context,
            RequesterAuthority authority) {
        this.commands = commands;
        this.changes = changes;
        this.accounts = accounts;
        this.records = records;
        this.context = context;
        this.authority = authority;
    }

    public Answer lifting(Command command, UUID accountId, UUID restrictionId) {
        command.actor().require(Action.LIFTING.permission);
        Codes.required(restrictionId, "restrictionId");
        return request(command, Action.LIFTING, accountId, Map.of("restrictionId", restrictionId.toString()), () -> {
            Account account =
                    changes.lock(command.actor().tenantId(), command.actor().bookId(), accountId);
            AccountRules.requireNotHeld(changes.held(account));
            AccountRules.requireLiftable(restriction(account, restrictionId));
        });
    }

    public Answer reopening(Command command, UUID accountId) {
        command.actor().require(Action.REOPENING.permission);
        return request(
                command,
                Action.REOPENING,
                accountId,
                Map.of(),
                () -> requireReopenable(
                        changes.lock(command.actor().tenantId(), command.actor().bookId(), accountId)));
    }

    public Answer closure(Command command, UUID accountId, Account.ClosedBy closedBy, String reasonCode) {
        Principal staff = command.actor();
        staff.require(Action.CLOSURE.permission);
        if (closedBy != Account.ClosedBy.BY_STAFF && closedBy != Account.ClosedBy.PROTECTIVE) {
            throw Problem.invalid("INVALID_REQUEST", "Staff close as staff or for protection");
        }
        if (closedBy == Account.ClosedBy.PROTECTIVE) {
            staff.require(StaffService.classPermission(Restriction.Level.PROTECTIVE));
        }
        Map<String, String> content = Map.of("closedBy", closedBy.name(), "reasonCode", Codes.code(reasonCode));
        return request(command, Action.CLOSURE, accountId, content, () -> {
            Account account = changes.lock(staff.tenantId(), staff.bookId(), accountId);
            AccountRules.requireNotHeld(changes.held(account));
            requireNotClosed(account);
        });
    }

    public Answer agent(Command command, UUID accountId, String agentRef) {
        command.actor().require(Action.AGENT.permission);
        if (agentRef == null || !agentRef.matches("[A-Za-z0-9._:-]{1,100}")) {
            throw Problem.invalid("INVALID_REQUEST", "An opaque agent reference is required");
        }
        return request(command, Action.AGENT, accountId, Map.of("agentRef", agentRef), () -> {
            Account account =
                    changes.lock(command.actor().tenantId(), command.actor().bookId(), accountId);
            AccountRules.requireNotHeld(changes.held(account));
            requireNotClosed(account);
        });
    }

    public Answer recoveryRelease(Command command) {
        command.actor().require(Action.RECOVERY_RELEASE.permission);
        return request(command, Action.RECOVERY_RELEASE, null, Map.of(), () -> {});
    }

    private Answer request(
            Command command, Action action, UUID accountId, Map<String, String> content, Runnable check) {
        Principal staff = command.actor();
        if (staff.bookId() == null) {
            throw Problem.forbidden();
        }
        Map<String, String> sorted = new TreeMap<>(content);
        List<Object> fields = List.of("change." + action, staff.bookId(), String.valueOf(accountId), sorted);
        return commands.run(command, staff.tenantId(), fields, () -> {
            check.run();
            long epoch = context.epochs().security();
            UUID id = UUID.randomUUID();
            String digest = Digests.sha256Hex(
                    action + "|" + staff.tenantId() + "|" + staff.bookId() + "|" + accountId + "|" + sorted);
            var now = context.now();
            records.request(
                    new Records.Change(
                            id,
                            staff.tenantId(),
                            staff.bookId(),
                            action.name(),
                            accountId,
                            sorted,
                            digest,
                            staff.name(),
                            "PENDING",
                            epoch,
                            now.plus(LIFE)),
                    now);
            return new Answer(true, Answer.map("changeId", id, "digest", digest, "state", "PENDING"));
        });
    }

    /** What an approver sees: the content whose digest they approve. */
    public Map<String, Object> view(Principal staff, UUID changeId) {
        Records.Change change = get(staff, changeId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("changeId", change.id());
        view.put("action", change.action());
        view.put("accountId", change.accountId());
        boolean hidden = protective(change) && !staff.has(StaffService.classPermission(Restriction.Level.PROTECTIVE));
        view.put(
                "content",
                hidden ? Map.of("closedBy", Views.UNDISCLOSED, "reasonCode", Views.UNDISCLOSED) : change.content());
        view.put("digest", change.digest());
        view.put("state", change.state());
        view.put("expiresAt", change.expiresAt().toString());
        return view;
    }

    private Records.Change get(Principal staff, UUID changeId) {
        if (java.util.Arrays.stream(Action.values()).noneMatch(action -> staff.has(action.permission))) {
            throw Problem.forbidden();
        }
        return commands.read(
                staff.tenantId(),
                () -> records.change(staff.tenantId(), changeId)
                        .filter(change -> change.bookId().equals(staff.bookId()))
                        .orElseThrow(Problem::notFound));
    }

    public Answer decide(Command command, Action action, UUID changeId, String digest, boolean approve) {
        Principal approver = command.actor();
        approver.require(action.permission);
        Records.Change seen = get(approver, changeId);
        if (!seen.action().equals(action.name())) {
            throw Problem.notFound();
        }
        List<String> needed = new ArrayList<>(List.of(action.permission));
        if (protective(seen)) {
            String permission = StaffService.classPermission(Restriction.Level.PROTECTIVE);
            approver.require(permission);
            needed.add(permission);
        }
        // Asked outside any transaction; its age is judged inside.
        RequesterAuthority.Answer requester =
                approve ? authority.ask(seen.requester(), needed, seen.tenantId(), seen.bookId()) : null;
        List<Object> fields = List.of("change.decision", changeId, "" + digest, approve);
        return commands.run(command, approver.tenantId(), fields, () -> {
            Records.Change change =
                    records.lockChange(approver.tenantId(), changeId).orElseThrow(Problem::notFound);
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
            if (change.requester().equals(approver.name())) {
                throw Problem.conflict("SAME_PRINCIPAL", "Nobody decides on their own request");
            }
            String state = "REJECTED";
            if (approve) {
                requireAuthorized(requester);
                apply(action, change, approver);
                state = "APPROVED";
            }
            records.decide(
                    change,
                    approve,
                    approver.name(),
                    command.reason(),
                    requester == null ? null : requester.decisionId(),
                    context.now());
            return Answer.done("changeId", changeId, "state", state);
        });
    }

    private void apply(Action action, Records.Change change, Principal approver) {
        if (action == Action.RECOVERY_RELEASE) {
            records.release(
                    change.tenantId(),
                    change.bookId(),
                    change.epoch(),
                    change.requester(),
                    approver.name(),
                    context.now());
            return;
        }
        Account account = changes.lock(change.tenantId(), change.bookId(), change.accountId());
        AccountRules.requireNotHeld(changes.held(account));
        switch (action) {
            case LIFTING -> {
                UUID restrictionId = UUID.fromString(change.content().get("restrictionId"));
                AccountRules.requireLiftable(restriction(account, restrictionId));
                records.lift(change.tenantId(), restrictionId, change.requester(), approver.name(), context.now());
                changes.apply(account, "PlayerAccountReleased", "LIFTED", approver.name(), Map.of());
            }
            case REOPENING -> {
                requireReopenable(account);
                // Reopened accounts come back suspended, so that somebody lifts that on purpose.
                Account reopened = account.reopened(Account.State.SUSPENDED);
                changes.restriction(
                        reopened,
                        Restriction.Kind.SUSPENSION,
                        Restriction.Level.COMMERCIAL,
                        Set.of(Restriction.ALL),
                        "REOPENED",
                        approver.name(),
                        null);
                changes.apply(reopened, "PlayerAccountReopened", "REOPENED", approver.name(), Map.of());
            }
            case CLOSURE -> {
                requireNotClosed(account);
                // A closure that the player asked for stays the player's and is never reopened.
                Account.ClosedBy by = records.closureAsked(change.tenantId(), account.id())
                        ? Account.ClosedBy.BY_PLAYER
                        : Account.ClosedBy.valueOf(change.content().get("closedBy"));
                String code = change.content().get("reasonCode");
                // Whoever the closure is recorded as, a protective one protects the identity, under the same guard.
                if (protective(change)) {
                    changes.restriction(
                            account,
                            Restriction.Kind.RESTRICTION,
                            Restriction.Level.PROTECTIVE,
                            Set.of(Restriction.ALL),
                            code,
                            approver.name(),
                            null);
                }
                changes.apply(
                        account.closedAs(by, code, context.now()),
                        "PlayerAccountClosed",
                        by.name(),
                        approver.name(),
                        Map.of("closedBy", by.name(), "reasonCode", code));
            }
            case AGENT -> {
                requireNotClosed(account);
                records.assignAgent(account, change.content().get("agentRef"), context.now());
            }
            default -> throw new IllegalStateException("Handled above");
        }
    }

    private Restriction restriction(Account account, UUID restrictionId) {
        return records.restrictions(account.tenantId(), account.id()).stream()
                .filter(item -> item.id().equals(restrictionId))
                .findFirst()
                .orElseThrow(Problem::notFound);
    }

    private void requireReopenable(Account account) {
        AccountRules.requireNotHeld(changes.held(account));
        AccountRules.requireReopenable(
                account,
                records.restrictions(account.tenantId(), account.id()),
                records.protectedIdentity(account.tenantId(), account.realmId(), account.subjectId()));
    }

    private static boolean protective(Records.Change change) {
        return Action.CLOSURE.name().equals(change.action())
                && Account.ClosedBy.PROTECTIVE.name().equals(change.content().get("closedBy"));
    }

    private static void requireNotClosed(Account account) {
        if (account.closed()) {
            throw Problem.conflict("ALREADY_CLOSED", "The account is closed");
        }
    }

    private static void requireAuthorized(RequesterAuthority.Answer answer) {
        boolean stale = System.nanoTime() - answer.sentAtNanos() > ANSWER_LIFE_NANOS;
        if (stale || answer.decision() == RequesterAuthority.Decision.UNKNOWN) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "AUTHORITY_UNAVAILABLE", "The requester cannot be confirmed", true);
        }
        if (answer.decision() != RequesterAuthority.Decision.AUTHORIZED) {
            throw Problem.conflict("REQUESTER_NOT_AUTHORIZED", "The requester may no longer request this");
        }
    }
}
