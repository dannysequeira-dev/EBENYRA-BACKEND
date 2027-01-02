package com.ebenyra.playeraccount.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.application.port.Journal;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.Sealer;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.AccountRules;
import com.ebenyra.playeraccount.domain.Masking;
import com.ebenyra.playeraccount.domain.Principal;
import com.ebenyra.playeraccount.domain.Restriction;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * What one member of staff does alone: reading, revealing, profile, restrictions, suspensions and protective cases.
 * Restricting needs the permission of the class beside {@code players:restrict} (C4 clarification 2).
 */
public class StaffService {

    private static final int MAX_RESULTS = 50;
    private static final Set<String> FIELDS = Set.of(
            "profile.givenName",
            "profile.familyName",
            "profile.birthDate",
            "contact.email",
            "contact.telephone",
            "external.reference");

    private final Commands commands;
    private final AccountChanges changes;
    private final AccountStore accounts;
    private final Records records;
    private final TransactionContext context;
    private final Journal journal;
    private final Sealer sealer;
    private final int revealsPerHour;

    public StaffService(
            Commands commands,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            TransactionContext context,
            Journal journal,
            Sealer sealer,
            int revealsPerHour) {
        this.commands = commands;
        this.changes = changes;
        this.accounts = accounts;
        this.records = records;
        this.context = context;
        this.journal = journal;
        this.sealer = sealer;
        this.revealsPerHour = revealsPerHour;
    }

    /** Cases and the other accounts of an identity are of the tenant: a book scope sees none of it. */
    private static void requireTenantScope(Principal staff) {
        if (staff.bookId() != null) {
            throw Problem.forbidden();
        }
    }

    private static void requireBook(Principal staff) {
        if (staff.bookId() == null) {
            throw Problem.forbidden();
        }
    }

    public static String classPermission(Restriction.Level level) {
        return "players:restrict." + level.name().toLowerCase(java.util.Locale.ROOT);
    }

    /** Bounded and masked, within one book. */
    public Map<String, Object> search(Principal staff, Long number, Account.State state, long after, int limit) {
        staff.require("players:read");
        requireBook(staff);
        if (limit < 1 || limit > MAX_RESULTS || after < 0) {
            throw Problem.invalid("INVALID_REQUEST", "Between 1 and 50 accounts are listed");
        }
        return commands.read(staff.tenantId(), () -> {
            // One book: the epoch and its release are asked once, whatever the size of the page.
            long epoch = context.epochs().security();
            boolean released = records.released(staff.tenantId(), staff.bookId(), epoch);
            List<Map<String, Object>> found =
                    accounts.search(staff.tenantId(), staff.bookId(), number, state, after, limit).stream()
                            .map(account -> Views.account(
                                    account,
                                    AccountRules.held(account, epoch, released),
                                    AccountRules.protectionUnknown(epoch),
                                    Views.readableBy(staff)))
                            .toList();
            return Map.of("accounts", found);
        });
    }

    public Map<String, Object> get(Principal staff, UUID accountId) {
        staff.require("players:read");
        return commands.read(staff.tenantId(), () -> {
            Account account = changes.find(staff.tenantId(), staff.bookId(), accountId);
            var readable = Views.readableBy(staff);
            var restrictions = records.restrictions(staff.tenantId(), accountId);
            Map<String, Object> view =
                    Views.account(account, changes.held(account), changes.protectionUnknown(), readable);
            if (account.closed()) {
                boolean staffDecided = records.closureAsked(staff.tenantId(), accountId);
                view.put("closedReason", Views.closedReason(account, restrictions, staffDecided, readable));
            }
            view.put("restrictions", Views.restrictions(restrictions, readable));
            view.put("history", Views.history(records.history(staff.tenantId(), accountId), restrictions, readable));
            Map<String, String> masked = new TreeMap<>();
            records.sealed(staff.tenantId(), accountId)
                    .forEach(value -> masked.put(value.name(), masked(value, accountId)));
            view.put("private", masked);
            records.agent(staff.tenantId(), accountId).ifPresent(agent -> view.put("agentRef", agent));
            view.put("closureRequested", records.closureAsked(staff.tenantId(), accountId));
            return view;
        });
    }

    private String masked(Records.Sealed value, UUID accountId) {
        try {
            return Masking.mask(value.name(), sealer.open(value, accountId));
        } catch (RuntimeException unreadable) {
            return Masking.mask(value.name(), null);
        }
    }

    /** The other accounts of the identity: tenant scope only, and no one book learns of another. */
    public Map<String, Object> otherAccounts(Principal staff, UUID accountId) {
        staff.require("players:cross-book.read");
        requireTenantScope(staff);
        return commands.read(staff.tenantId(), () -> {
            Account account = changes.find(staff.tenantId(), null, accountId);
            return Map.of(
                    "accounts",
                    accounts.ofIdentity(staff.tenantId(), account.realmId(), account.subjectId()).stream()
                            .filter(other -> !other.id().equals(accountId))
                            .map(other -> Views.account(
                                    other, changes.held(other), changes.protectionUnknown(), Views.readableBy(staff)))
                            .toList());
        });
    }

    /** One field, with a reason, limited for each person and recorded. Nothing of the value is stored again. */
    public Map<String, String> reveal(Command command, UUID accountId, String field) {
        Principal staff = command.actor();
        staff.require("players:reveal");
        return commands.unreceipted(staff.tenantId(), () -> {
            Account account = changes.find(staff.tenantId(), staff.bookId(), accountId);
            var since = context.now().minus(Duration.ofHours(1));
            if (records.reveals(staff.tenantId(), staff.name(), since) >= revealsPerHour) {
                throw Problem.conflict("REVEAL_LIMIT", "No more fields are revealed for now");
            }
            var value = records.sealed(staff.tenantId(), accountId).stream()
                    .filter(found -> found.name().equals(field))
                    .findFirst()
                    .orElseThrow(Problem::notFound);
            records.revealed(account, field, staff.name(), command.reason(), context.now());
            journal.audit(staff.tenantId(), staff, "account.reveal", command.reason(), "REVEALED");
            return Map.of("field", field, "value", sealer.open(value, accountId));
        });
    }

    public Answer profile(Command command, UUID accountId, Map<String, String> values) {
        Principal staff = command.actor();
        staff.require("players:profile.write");
        if (values == null
                || values.isEmpty()
                || !FIELDS.containsAll(values.keySet())
                || !values.values().stream()
                        .allMatch(value -> value != null && !value.isBlank() && value.length() <= 254)) {
            throw Problem.invalid("INVALID_PROFILE", "Only approved fields are changed");
        }
        TreeMap<String, String> sorted = new TreeMap<>(values);
        // The receipt holds a digest of the command, never a value.
        List<Object> content = new ArrayList<>();
        content.add(accountId);
        sorted.forEach((name, value) -> {
            content.add(name);
            content.add(value);
        });
        String digest = sealer.fingerprint(RequestHash.of(content.toArray()));
        return commands.run(command, staff.tenantId(), List.of("account.profile", accountId, digest), () -> {
            Account account = changes.lock(staff.tenantId(), staff.bookId(), accountId);
            AccountRules.requireNotHeld(changes.held(account));
            sorted.forEach((name, value) -> records.seal(account, sealer.seal(name, value, accountId), context.now()));
            Account saved = changes.apply(
                    account,
                    "ProfileUpdated",
                    "PROFILE",
                    staff.name(),
                    Map.of("fields", String.join(",", sorted.keySet())));
            return Answer.done("accountId", saved.id(), "version", saved.version());
        });
    }

    /** Also while the account is held or closed: it only takes away. */
    public Answer restrict(
            Command command,
            UUID accountId,
            Restriction.Kind kind,
            Restriction.Level level,
            Set<String> operations,
            String reasonCode) {
        Principal staff = command.actor();
        staff.require("players:restrict");
        staff.require(classPermission(Codes.required(level, "class")));
        Set<String> named = kind == Restriction.Kind.SUSPENSION ? Set.of(Restriction.ALL) : operations;
        AccountRules.operations(named);
        List<Object> fields =
                List.of("account.restrict", accountId, kind, level, new TreeSet<>(named), Codes.code(reasonCode));
        return commands.run(command, staff.tenantId(), fields, () -> {
            Account account = changes.lock(staff.tenantId(), staff.bookId(), accountId);
            Restriction added = changes.restriction(account, kind, level, named, reasonCode, staff.name(), null);
            Account saved = changes.apply(
                    account,
                    kind == Restriction.Kind.SUSPENSION ? "PlayerAccountSuspended" : "PlayerAccountRestricted",
                    reasonCode,
                    staff.name(),
                    Map.of("class", level.name(), "reasonCode", reasonCode));
            return Answer.done("accountId", saved.id(), "restrictionId", added.id(), "state", saved.state());
        });
    }

    /**
     * A case of tenant scope on the identity of an account. It lists every account of the identity; each is restricted
     * with a command of its own, so that nothing spreads by itself and a failure is visible.
     */
    public Answer openCase(Command command, UUID accountId, String reasonCode) {
        Principal staff = command.actor();
        staff.require("players:case.open");
        requireTenantScope(staff);
        String code = Codes.code(reasonCode);
        return commands.run(command, staff.tenantId(), List.of("case.open", accountId, code), () -> {
            Account seen = changes.find(staff.tenantId(), null, accountId);
            records.guard(staff.tenantId(), seen.realmId(), seen.subjectId());
            Records.Case opened = new Records.Case(
                    UUID.randomUUID(), staff.tenantId(), seen.realmId(), seen.subjectId(), code, context.now());
            records.openCase(opened, staff.name());
            accounts.ofIdentity(staff.tenantId(), seen.realmId(), seen.subjectId())
                    .forEach(account -> records.caseAccount(opened.id(), account, "PENDING", null, context.now()));
            records.attach(staff.tenantId(), seen.realmId(), seen.subjectId(), opened.id());
            journal.fact(
                    new Journal.Fact(
                            "ProtectiveCaseOpened",
                            "ProtectiveCase",
                            opened.id(),
                            1,
                            staff.tenantId(),
                            null,
                            Map.of("reasonCode", code)),
                    staff.name());
            return Answer.done("caseId", opened.id());
        });
    }

    public Answer restrictCaseAccount(
            Command command, UUID caseId, UUID accountId, Restriction.Level level, String reasonCode) {
        Principal staff = command.actor();
        staff.require("players:restrict");
        if (level == Restriction.Level.COMMERCIAL) {
            throw Problem.invalid("INVALID_REQUEST", "A case restricts for compliance or protection");
        }
        staff.require(classPermission(Codes.required(level, "class")));
        String code = Codes.code(reasonCode);
        List<Object> fields = List.of("case.restrict", caseId, accountId, level, code);
        try {
            return commands.run(command, staff.tenantId(), fields, () -> {
                Records.Case open =
                        records.protectiveCase(staff.tenantId(), caseId).orElseThrow(Problem::notFound);
                Account account = changes.lock(staff.tenantId(), staff.bookId(), accountId);
                if (!account.subjectId().equals(open.subjectId())
                        || !account.realmId().equals(open.realmId())) {
                    throw Problem.notFound();
                }
                boolean done = records.caseAccounts(staff.tenantId(), caseId).stream()
                        .anyMatch(item -> item.accountId().equals(accountId) && "RESTRICTED".equals(item.state()));
                if (!done) {
                    changes.restriction(
                            account,
                            Restriction.Kind.RESTRICTION,
                            level,
                            Set.of(Restriction.ALL),
                            code,
                            staff.name(),
                            caseId);
                    changes.apply(
                            account,
                            "PlayerAccountRestricted",
                            code,
                            staff.name(),
                            Map.of("class", level.name(), "reasonCode", code));
                    records.caseAccount(caseId, account, "RESTRICTED", null, context.now());
                }
                return Answer.done("caseId", caseId, "accountId", accountId, "state", "RESTRICTED");
            });
        } catch (RuntimeException failed) {
            if (!(failed instanceof Problem problem)
                    || problem.kind() != com.ebenyra.common.domain.exceptions.ErrorKind.NOT_FOUND) {
                failed(staff.tenantId(), caseId, accountId, failed);
            }
            throw failed;
        }
    }

    /** Records in a transaction of its own that an account of a case is still not restricted. */
    private void failed(UUID tenantId, UUID caseId, UUID accountId, RuntimeException cause) {
        commands.unreceipted(tenantId, () -> {
            boolean pending = records.caseAccounts(tenantId, caseId).stream()
                    .anyMatch(item -> item.accountId().equals(accountId) && !"RESTRICTED".equals(item.state()));
            if (pending) {
                records.caseAccount(
                        caseId,
                        changes.find(tenantId, null, accountId),
                        "FAILED",
                        cause instanceof Problem problem ? problem.code() : "FAILED",
                        context.now());
            }
            return pending;
        });
    }

    public Map<String, Object> protectiveCase(Principal staff, UUID caseId) {
        staff.require("players:case.open");
        requireTenantScope(staff);
        return commands.read(staff.tenantId(), () -> {
            Records.Case open = records.protectiveCase(staff.tenantId(), caseId).orElseThrow(Problem::notFound);
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("caseId", open.id());
            view.put("reasonCode", open.reasonCode());
            view.put("openedAt", open.openedAt().toString());
            view.put("accounts", records.caseAccounts(staff.tenantId(), caseId));
            return view;
        });
    }

    /** Protective requests of players for which nobody opened a case yet. None can be declined. */
    public Map<String, Object> protectiveRequests(Principal staff) {
        staff.require("players:case.open");
        requireTenantScope(staff);
        return commands.read(staff.tenantId(), () -> Map.of("requests", records.openRequests(staff.tenantId())));
    }
}
