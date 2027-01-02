package com.ebenyra.playeraccount.application.port;

import com.ebenyra.playeraccount.domain.Account;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The account aggregate and the preferences (ADR-027). Every read answers from the database, never from memory. */
public interface AccountStore {

    Optional<Account> find(UUID tenantId, UUID accountId);

    /** As {@link #find}, holding the row until the transaction ends. */
    Optional<Account> lock(UUID tenantId, UUID accountId);

    Optional<Account> ofSubject(UUID tenantId, UUID bookId, UUID subjectId);

    /** Every account of the identity in the realm of a tenant, in the order of their identifiers. */
    List<Account> ofIdentity(UUID tenantId, UUID realmId, UUID subjectId);

    /** Bounded, by number. */
    List<Account> search(UUID tenantId, UUID bookId, Long number, Account.State state, long after, int limit);

    /** Opens a new account; the database refuses a second one for the subject in the book. */
    Account open(Account account);

    /** Writes state and closure over the version that was read, and answers the new account. */
    Account save(Account account);

    Map<String, String> preferences(UUID tenantId, UUID accountId);

    void preference(Account account, String name, String value);
}
