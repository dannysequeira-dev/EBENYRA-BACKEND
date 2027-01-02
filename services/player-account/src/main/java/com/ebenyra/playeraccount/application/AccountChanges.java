package com.ebenyra.playeraccount.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.application.port.Journal;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.TransactionContext;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.AccountRules;
import com.ebenyra.playeraccount.domain.Restriction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** What every change of an account does: lock the identity, judge the hold, write the state, history and fact. */
public class AccountChanges {

    private final AccountStore accounts;
    private final Records records;
    private final Journal journal;
    private final TransactionContext context;

    public AccountChanges(AccountStore accounts, Records records, Journal journal, TransactionContext context) {
        this.accounts = accounts;
        this.records = records;
        this.journal = journal;
        this.context = context;
    }

    Account find(UUID tenantId, UUID bookId, UUID accountId) {
        return accounts.find(tenantId, accountId)
                .filter(account -> bookId == null || account.bookId().equals(bookId))
                .orElseThrow(Problem::notFound);
    }

    /** The subject guard first, then the account: the order of every change. */
    Account lock(UUID tenantId, UUID bookId, UUID accountId) {
        Account seen = find(tenantId, bookId, accountId);
        records.guard(tenantId, seen.realmId(), seen.subjectId());
        return accounts.lock(tenantId, accountId).orElseThrow(Problem::notFound);
    }

    boolean held(Account account) {
        long epoch = context.epochs().security();
        return AccountRules.held(account, epoch, records.released(account.tenantId(), account.bookId(), epoch));
    }

    boolean protectionUnknown(Account account) {
        return AccountRules.protectionUnknown(account, context.epochs().security());
    }

    Restriction restriction(
            Account account,
            Restriction.Kind kind,
            Restriction.Level level,
            Set<String> operations,
            String reasonCode,
            String actor,
            UUID caseId) {
        Restriction added = new Restriction(
                UUID.randomUUID(),
                account.tenantId(),
                account.bookId(),
                account.id(),
                kind,
                level,
                AccountRules.operations(operations),
                Codes.code(reasonCode),
                actor,
                context.now(),
                caseId,
                null);
        records.restrict(added);
        return added;
    }

    /** Derives the state from what now holds, and records it with its history and fact. */
    Account apply(Account account, String event, String cause, String actor, Map<String, String> data) {
        List<Restriction> restrictions = records.restrictions(account.tenantId(), account.id());
        Account saved = accounts.save(account.in(AccountRules.state(account, restrictions)));
        records.status(saved, cause, actor, context.now());
        fact(saved, event, actor, data);
        return saved;
    }

    void fact(Account account, String event, String actor, Map<String, String> data) {
        Map<String, String> payload = new LinkedHashMap<>(data);
        payload.put("state", account.state().name());
        journal.fact(
                new Journal.Fact(
                        event,
                        "PlayerAccount",
                        account.id(),
                        account.version(),
                        account.tenantId(),
                        account.bookId(),
                        payload),
                actor);
    }
}
