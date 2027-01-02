package com.ebenyra.playeraccount.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.application.port.AccountStore;
import com.ebenyra.playeraccount.domain.Account;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.stereotype.Repository;

/**
 * The account and the preferences through Jakarta Persistence (ADR-027). A read by identifier flushes and reloads, so
 * that it never answers from an earlier read of the same transaction; a lock is explicit SQL followed by that read.
 * Every write is flushed. The version column also refuses a write over a row that changed.
 */
@Repository
public class JpaAccountStore implements AccountStore {

    private final EntityManager entities;
    private final JdbcClient jdbc;

    public JpaAccountStore(EntityManagerFactory factory, JdbcClient jdbc) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Account> find(UUID tenantId, UUID accountId) {
        entities.flush();
        AccountRow row = entities.find(AccountRow.class, accountId);
        if (row != null) {
            entities.refresh(row);
        }
        return Optional.ofNullable(row)
                .filter(found -> found.tenantId().equals(tenantId))
                .map(AccountRow::value);
    }

    @Override
    public Optional<Account> lock(UUID tenantId, UUID accountId) {
        jdbc.sql("SELECT 1 FROM player_account WHERE id = :id AND tenant_id = :tenant FOR NO KEY UPDATE")
                .param("id", accountId)
                .param("tenant", tenantId)
                .query(Integer.class)
                .optional();
        return find(tenantId, accountId);
    }

    @Override
    public Optional<Account> ofSubject(UUID tenantId, UUID bookId, UUID subjectId) {
        return entities.createQuery(
                        "SELECT a FROM AccountRow a WHERE a.tenantId = :tenant AND a.bookId = :book "
                                + "AND a.subjectId = :subject",
                        AccountRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("book", bookId)
                .setParameter("subject", subjectId)
                .getResultStream()
                .map(AccountRow::value)
                .findFirst();
    }

    @Override
    public List<Account> ofIdentity(UUID tenantId, UUID realmId, UUID subjectId) {
        return entities.createQuery(
                        "SELECT a FROM AccountRow a WHERE a.tenantId = :tenant AND a.realmId = :realm "
                                + "AND a.subjectId = :subject ORDER BY a.id",
                        AccountRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("realm", realmId)
                .setParameter("subject", subjectId)
                .getResultStream()
                .map(AccountRow::value)
                .toList();
    }

    @Override
    public List<Account> search(UUID tenantId, UUID bookId, Long number, Account.State state, long after, int limit) {
        String query = "SELECT a FROM AccountRow a WHERE a.tenantId = :tenant AND a.bookId = :book "
                + "AND a.number > :after"
                + (number == null ? "" : " AND a.number = :number")
                + (state == null ? "" : " AND a.state = :state")
                + " ORDER BY a.number";
        var typed = entities.createQuery(query, AccountRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("book", bookId)
                .setParameter("after", after)
                .setMaxResults(limit);
        if (number != null) {
            typed.setParameter("number", number);
        }
        if (state != null) {
            typed.setParameter("state", state);
        }
        return typed.getResultStream().map(AccountRow::value).toList();
    }

    @Override
    public Account open(Account account) {
        AccountRow row = new AccountRow(account);
        entities.persist(row);
        entities.flush();
        return row.value();
    }

    @Override
    public Account save(Account account) {
        AccountRow row = entities.find(AccountRow.class, account.id());
        if (row == null || row.version() != account.version()) {
            throw Problem.conflict("STALE_VERSION", "The account changed since it was read");
        }
        if (!row.take(account)) {
            entities.lock(row, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        }
        entities.flush();
        return row.value();
    }

    @Override
    public Map<String, String> preferences(UUID tenantId, UUID accountId) {
        Map<String, String> values = new LinkedHashMap<>();
        entities.createQuery(
                        "SELECT p FROM PreferenceRow p WHERE p.tenantId = :tenant AND p.accountId = :account "
                                + "ORDER BY p.name",
                        PreferenceRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("account", accountId)
                .getResultStream()
                .forEach(row -> values.put(row.name(), row.value()));
        return values;
    }

    @Override
    public void preference(Account account, String name, String value) {
        PreferenceRow row = entities.find(PreferenceRow.class, new PreferenceRow.Key(account.id(), name));
        boolean added = row == null;
        if (added) {
            row = new PreferenceRow(account.id(), name, account.tenantId(), account.bookId());
        }
        row.set(value);
        if (added) {
            entities.persist(row);
        }
        entities.flush();
    }

    @Entity(name = "AccountRow")
    @Table(name = "player_account")
    @DynamicUpdate
    static class AccountRow {

        @Id
        private UUID id;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Column(name = "book_id", nullable = false, updatable = false)
        private UUID bookId;

        @Column(name = "realm_id", nullable = false, updatable = false)
        private UUID realmId;

        @Column(name = "subject_id", nullable = false, updatable = false)
        private UUID subjectId;

        @Column(nullable = false, updatable = false)
        private long number;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private Account.State state;

        @Version
        @Column(nullable = false)
        private long version;

        @Column(name = "opened_epoch", nullable = false, updatable = false)
        private long openedEpoch;

        @Column(name = "opened_at", nullable = false, updatable = false)
        private Instant openedAt;

        @Enumerated(EnumType.STRING)
        @Column(name = "closed_by")
        private Account.ClosedBy closedBy;

        @Column(name = "closed_reason")
        private String closedReason;

        @Column(name = "closed_at")
        private Instant closedAt;

        protected AccountRow() {}

        AccountRow(Account account) {
            id = account.id();
            tenantId = account.tenantId();
            bookId = account.bookId();
            realmId = account.realmId();
            subjectId = account.subjectId();
            number = account.number();
            version = account.version();
            openedEpoch = account.openedEpoch();
            openedAt = account.openedAt();
            take(account);
        }

        /** Whether anything differs, before it is taken over. */
        boolean take(Account account) {
            boolean dirty = state != account.state() || closedBy != account.closedBy();
            state = account.state();
            closedBy = account.closedBy();
            closedReason = account.closedReason();
            closedAt = account.closedAt();
            return dirty;
        }

        long version() {
            return version;
        }

        Account value() {
            return new Account(
                    id,
                    tenantId,
                    bookId,
                    realmId,
                    subjectId,
                    number,
                    state,
                    version,
                    openedEpoch,
                    openedAt,
                    closedBy,
                    closedReason,
                    closedAt);
        }

        UUID tenantId() {
            return tenantId;
        }
    }

    @Entity(name = "PreferenceRow")
    @Table(name = "preference")
    @IdClass(PreferenceRow.Key.class)
    @DynamicUpdate
    static class PreferenceRow {

        record Key(UUID accountId, String name) implements Serializable {}

        @Id
        @Column(name = "account_id")
        private UUID accountId;

        @Id
        private String name;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Column(name = "book_id", nullable = false, updatable = false)
        private UUID bookId;

        @Column(nullable = false)
        private String value;

        @Column(name = "updated_at", nullable = false)
        private Instant updatedAt;

        protected PreferenceRow() {}

        PreferenceRow(UUID accountId, String name, UUID tenantId, UUID bookId) {
            this.accountId = accountId;
            this.name = name;
            this.tenantId = tenantId;
            this.bookId = bookId;
        }

        void set(String next) {
            value = next;
            updatedAt = Instant.now();
        }

        String name() {
            return name;
        }

        String value() {
            return value;
        }
    }
}
