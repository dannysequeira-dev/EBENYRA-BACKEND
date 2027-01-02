package com.ebenyra.playeraccount.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.application.port.BookDirectory;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.AccountRules;
import com.ebenyra.playeraccount.domain.Book;
import com.ebenyra.playeraccount.domain.Principal;
import com.ebenyra.playeraccount.domain.Restriction;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What a player does with the own account. The account comes from the subject and book of the context, and for an
 * existing account the context has to name it as well; a request never chooses one.
 */
public class SelfService {

    private static final Set<String> PREFERENCES = Set.of("locale", "oddsFormat", "marketing");

    /** What S03 needs to open accounts. */
    public record Settings(String termsVersion, long numberStart, long numberBlock) {}

    private final Commands commands;
    private final AccountChanges changes;
    private final AccountStore accounts;
    private final Records records;
    private final TransactionContext context;
    private final BookDirectory directory;
    private final Settings settings;

    public SelfService(
            Commands commands,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            TransactionContext context,
            BookDirectory directory,
            Settings settings) {
        this.commands = commands;
        this.changes = changes;
        this.accounts = accounts;
        this.records = records;
        this.context = context;
        this.directory = directory;
        this.settings = settings;
    }

    public Map<String, Object> me(Principal player) {
        player.require("account:self.read");
        return commands.read(player.tenantId(), () -> {
            Account account = own(player);
            Map<String, Object> view =
                    Views.account(account, changes.held(account), changes.protectionUnknown(), level -> false);
            if (account.closed()) {
                view.put("closedReason", Views.UNDISCLOSED);
            }
            view.put("restrictions", Views.blocked(records.restrictions(player.tenantId(), account.id())));
            view.put("history", Views.ownHistory(records.history(player.tenantId(), account.id())));
            return view;
        });
    }

    public Map<String, String> preferences(Principal player) {
        player.require("account:self.read");
        return commands.read(
                player.tenantId(),
                () -> accounts.preferences(player.tenantId(), own(player).id()));
    }

    /**
     * Opens the account, or answers the one that exists. A closed one never reopens by joining. The account is open and
     * can do nothing that needs eligibility.
     */
    public Answer join(Command command, boolean acceptTerms, String termsVersion) {
        Principal player = command.actor();
        player.require("account:self.join");
        if (!acceptTerms || !settings.termsVersion().equals(termsVersion)) {
            throw Problem.invalid("TERMS_NOT_ACCEPTED", "The current terms must be accepted");
        }
        // S01 is asked outside any transaction; without an answer nothing is opened.
        Book book = book(player.bookId());
        if (!book.tenantId().equals(player.tenantId()) || book.realmId() == null) {
            throw Problem.notFound();
        }
        UUID subject = UUID.fromString(player.name());
        List<Object> fields = List.of("account.join", player.bookId(), termsVersion);
        return commands.run(command, player.tenantId(), fields, () -> {
            records.guard(player.tenantId(), book.realmId(), subject);
            var existing = accounts.ofSubject(player.tenantId(), player.bookId(), subject);
            if (existing.isPresent()) {
                Account account = existing.get();
                if (account.closed()) {
                    throw Problem.conflict("ALREADY_CLOSED", "The account is closed and is not opened by joining");
                }
                AccountRules.requireNotHeld(changes.held(account));
                records.acceptTerms(account, termsVersion, context.now());
                return answer(account);
            }
            if (!book.open()) {
                throw Problem.conflict("REGISTRATION_NOT_ALLOWED", "The book takes no new player");
            }
            return answer(open(player, book, subject, termsVersion));
        });
    }

    private Account open(Principal player, Book book, UUID subject, String termsVersion) {
        long epoch = context.epochs().security();
        long number = records.nextNumber(
                        player.tenantId(), player.bookId(), epoch, settings.numberStart(), settings.numberBlock())
                .orElseThrow(() -> Problem.conflict("BOOK_NUMBERS_EXHAUSTED", "The block of numbers is used up"));
        boolean guarded = records.protectedIdentity(player.tenantId(), book.realmId(), subject);
        Account account = new Account(
                UUID.randomUUID(),
                player.tenantId(),
                player.bookId(),
                book.realmId(),
                subject,
                number,
                guarded ? Account.State.RESTRICTED : Account.State.OPEN,
                1,
                epoch,
                context.now(),
                null,
                null,
                null);
        Account added = accounts.open(account);
        records.status(added, "JOINED", player.name(), context.now());
        records.acceptTerms(added, termsVersion, context.now());
        if (guarded) {
            changes.restriction(
                    added,
                    Restriction.Kind.RESTRICTION,
                    Restriction.Level.PROTECTIVE,
                    Set.of(Restriction.ALL),
                    "IDENTITY_PROTECTION",
                    "player-account",
                    null);
            records.casesOf(player.tenantId(), book.realmId(), subject)
                    .forEach(open -> records.caseAccount(open.id(), added, "RESTRICTED", null, context.now()));
        }
        changes.fact(added, "PlayerAccountOpened", player.name(), Map.of());
        return added;
    }

    public Answer preference(Command command, Map<String, String> values) {
        Principal player = command.actor();
        player.require("account:self.update");
        if (values == null
                || values.isEmpty()
                || !PREFERENCES.containsAll(values.keySet())
                || !values.values().stream()
                        .allMatch(value -> value != null && value.matches("[A-Za-z0-9._-]{1,64}"))) {
            throw Problem.invalid("INVALID_PREFERENCE", "Only known preferences are stored");
        }
        TreeMap<String, String> sorted = new TreeMap<>(values);
        return commands.run(command, player.tenantId(), List.of("account.preferences", sorted), () -> {
            Account account = lockOwn(player);
            AccountRules.requireNotHeld(changes.held(account));
            if (account.closed()) {
                throw Problem.conflict("ALREADY_CLOSED", "The account is closed");
            }
            sorted.forEach((name, value) -> accounts.preference(account, name, value));
            return answer(account);
        });
    }

    /**
     * Self-protection: a protective restriction of this account at once, and a request to the officers for a case. It
     * cannot be undone in this spec, and it also works while the account is on hold: it only takes away.
     */
    public Answer protect(Command command) {
        Principal player = command.actor();
        player.require("account:self.protect");
        return commands.run(command, player.tenantId(), List.of("account.protect", player.bookId()), () -> {
            Account account = lockOwn(player);
            changes.restriction(
                    account,
                    Restriction.Kind.RESTRICTION,
                    Restriction.Level.PROTECTIVE,
                    Set.of(Restriction.ALL),
                    "SELF_PROTECTION",
                    player.name(),
                    null);
            records.protectiveRequest(UUID.randomUUID(), account, context.now());
            Account saved = changes.apply(
                    account,
                    "PlayerAccountRestricted",
                    "SELF_PROTECTION",
                    player.name(),
                    Map.of("class", "PROTECTIVE"));
            return Answer.done("accountId", saved.id(), "state", saved.state(), "covers", "THIS_ACCOUNT_ONLY");
        });
    }

    /** The player may ask in every state; while suspended the request is kept and staff decide. */
    public Answer close(Command command, String reasonCode) {
        Principal player = command.actor();
        player.require("account:self.close");
        String code = Codes.code(reasonCode);
        return commands.run(command, player.tenantId(), List.of("account.close", player.bookId(), code), () -> {
            Account account = lockOwn(player);
            if (account.closed()) {
                throw Problem.conflict("ALREADY_CLOSED", "The account is closed");
            }
            if (account.state() == Account.State.SUSPENDED) {
                records.closureRequested(account, code, context.now());
                return Answer.done("accountId", account.id(), "state", account.state(), "closure", "REQUESTED");
            }
            Account saved = changes.apply(
                    account.closedAs(Account.ClosedBy.BY_PLAYER, code, context.now()),
                    "PlayerAccountClosed",
                    "BY_PLAYER",
                    player.name(),
                    Map.of("closedBy", "BY_PLAYER", "reasonCode", code));
            return answer(saved);
        });
    }

    private Account own(Principal player) {
        return accounts.ofSubject(player.tenantId(), player.bookId(), UUID.fromString(player.name()))
                .filter(account -> account.id().equals(player.accountId()))
                .orElseThrow(Problem::notFound);
    }

    private Account lockOwn(Principal player) {
        return changes.lock(player.tenantId(), player.bookId(), own(player).id());
    }

    private Book book(UUID bookId) {
        try {
            return directory.book(bookId).orElseThrow(Problem::notFound);
        } catch (Problem refused) {
            throw refused;
        } catch (RuntimeException unavailable) {
            throw new Problem(ErrorKind.UNAVAILABLE, "UNAVAILABLE", "The book cannot be read", true);
        }
    }

    private static Answer answer(Account account) {
        return Answer.done("accountId", account.id(), "number", account.number(), "state", account.state());
    }
}
