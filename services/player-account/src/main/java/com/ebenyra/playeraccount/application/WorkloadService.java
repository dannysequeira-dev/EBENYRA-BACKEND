package com.ebenyra.playeraccount.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.application.port.EligibilityAuthorities;
import com.ebenyra.playeraccount.application.port.Journal;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Eligibility;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What other services ask: the account of a subject, eligibility and the facts. */
public class WorkloadService {

    private static final int PAGE = 100;

    private final Commands commands;
    private final UnitOfWork transaction;
    private final TransactionContext context;
    private final EpochService epochs;
    private final AccountChanges changes;
    private final AccountStore accounts;
    private final Records records;
    private final Journal journal;
    private final EligibilityAuthorities authorities;

    public WorkloadService(
            Commands commands,
            UnitOfWork transaction,
            TransactionContext context,
            EpochService epochs,
            AccountChanges changes,
            AccountStore accounts,
            Records records,
            Journal journal,
            EligibilityAuthorities authorities) {
        this.commands = commands;
        this.transaction = transaction;
        this.context = context;
        this.epochs = epochs;
        this.changes = changes;
        this.accounts = accounts;
        this.records = records;
        this.journal = journal;
        this.authorities = authorities;
    }

    /** Asked by S02. A closed account is named too: its holder may still read it. */
    public Map<String, Object> lookup(Workload caller, UUID tenantId, UUID bookId, UUID subjectId) {
        caller.require("players:account.lookup");
        return commands.read(tenantId, () -> {
            Map<String, Object> answer = new LinkedHashMap<>();
            accounts.ofSubject(tenantId, bookId, subjectId).ifPresent(account -> answer.put("accountId", account.id()));
            return answer;
        });
    }

    /**
     * A composition for display and pre-checks. Without S04, S05 and S18 it is never {@code PERMITTED}; an owner that
     * commits money or a wager asks the authorities itself.
     */
    public Map<String, Object> eligibility(
            Workload caller, UUID tenantId, UUID bookId, UUID accountId, String operation) {
        caller.require("players:eligibility.read");
        caller.requireBook(tenantId, bookId);
        if (operation == null || !operation.matches("[A-Z][A-Z0-9_]{1,39}")) {
            throw Problem.invalid("INVALID_REQUEST", "An operation is required");
        }
        record Own(Account account, Eligibility.Check check) {}
        Own own = commands.read(tenantId, () -> {
            Account account = changes.find(tenantId, bookId, accountId);
            return new Own(
                    account,
                    Eligibility.own(
                            account,
                            records.restrictions(tenantId, accountId),
                            changes.protectionUnknown(account),
                            operation));
        });
        // The other authorities are asked outside any transaction.
        List<Eligibility.Check> checks = new ArrayList<>();
        checks.add(own.check());
        authorities.ask(tenantId, bookId, accountId, own.account().subjectId(), operation).stream()
                .map(Eligibility::remote)
                .forEach(checks::add);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("accountId", accountId);
        answer.put("operation", operation);
        answer.put("outcome", Eligibility.combine(checks));
        answer.put("checks", checks);
        return answer;
    }

    /** The facts in commit order. A reader of an earlier epoch reads the state again. */
    public Map<String, Object> facts(Workload caller, Long epoch, long after) {
        caller.require("players:facts.read");
        epochs.requireOpen();
        return transaction.snapshot(() -> {
            context.platform();
            long current = context.epochs().security();
            if (after < 0 || (epoch == null ? after != 0 : epoch != current)) {
                throw Problem.conflict("POSITION_EXPIRED", "The position is of another epoch; start at 0");
            }
            if (after > journal.factHead()) {
                throw Problem.conflict("POSITION_AHEAD", "The position is beyond the last fact");
            }
            List<Journal.Published> page = journal.factsAfter(after, PAGE);
            return Map.of(
                    "epoch",
                    current,
                    "nextAfter",
                    page.isEmpty() ? after : page.getLast().position(),
                    "facts",
                    page);
        });
    }

    /** For the metrics. */
    public long openProtectiveRequests() {
        return transaction.readOnly(() -> {
            context.platform();
            return records.openRequestCount();
        });
    }
}
