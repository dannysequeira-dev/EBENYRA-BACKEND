package com.ebenyra.tenancypolicy.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.domain.Book;
import com.ebenyra.tenancypolicy.domain.BookState;
import com.ebenyra.tenancypolicy.domain.Brand;
import com.ebenyra.tenancypolicy.domain.DomainBinding;
import com.ebenyra.tenancypolicy.domain.DomainState;
import com.ebenyra.tenancypolicy.domain.Operator;
import com.ebenyra.tenancypolicy.domain.PartyState;
import com.ebenyra.tenancypolicy.domain.Tenant;
import com.ebenyra.tenancypolicy.domain.TenantState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.stereotype.Repository;

/**
 * The aggregates through Jakarta Persistence (ADR-027). A read flushes and reloads, so that it never answers from an
 * earlier read of the same transaction; a lock is explicit SQL followed by that read. Every write is flushed, so that
 * the SQL that reads the same rows sees it. The version column also refuses a write over a row that changed.
 */
@Repository
public class JpaOrganizationStore implements Organization {

    private final EntityManager entities;
    private final JdbcClient jdbc;

    public JpaOrganizationStore(EntityManagerFactory factory, JdbcClient jdbc) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Tenant> tenant(UUID tenantId) {
        return current(TenantRow.class, tenantId).map(TenantRow::value);
    }

    @Override
    public Optional<Tenant> lockTenant(UUID tenantId, boolean exclusive) {
        lock("SELECT 1 FROM tenant WHERE id = :id", tenantId, tenantId, exclusive);
        return tenant(tenantId);
    }

    @Override
    public void add(Tenant tenant) {
        insert(new TenantRow(tenant));
    }

    @Override
    public void save(Tenant tenant) {
        TenantRow row = entities.find(TenantRow.class, tenant.id());
        boolean dirty = row.state != tenant.state() || row.confirmedEpoch != tenant.confirmedEpoch();
        row.state = tenant.state();
        row.confirmedEpoch = tenant.confirmedEpoch();
        advance(row, dirty);
    }

    @Override
    public Optional<Operator> operator(UUID tenantId, UUID id) {
        return current(OperatorRow.class, id)
                .filter(row -> row.tenantId.equals(tenantId))
                .map(OperatorRow::value);
    }

    @Override
    public Optional<Operator> lockOperator(UUID tenantId, UUID id, boolean exclusive) {
        lock("SELECT 1 FROM operator WHERE id = :id AND tenant_id = :tenant", id, tenantId, exclusive);
        return operator(tenantId, id);
    }

    @Override
    public void add(Operator operator) {
        insert(new OperatorRow(operator));
    }

    @Override
    public void save(Operator operator) {
        OperatorRow row = entities.find(OperatorRow.class, operator.id());
        boolean dirty = row.state != operator.state();
        row.state = operator.state();
        advance(row, dirty);
    }

    @Override
    public Optional<Book> book(UUID tenantId, UUID id) {
        return current(BookRow.class, id)
                .filter(row -> row.tenantId.equals(tenantId))
                .map(BookRow::value);
    }

    @Override
    public Optional<Book> lockBook(UUID tenantId, UUID id) {
        // No key update: a child inserted meanwhile takes a key share lock on the book, which this does not refuse.
        lock("SELECT 1 FROM book WHERE id = :id AND tenant_id = :tenant", id, tenantId, true);
        return book(tenantId, id);
    }

    @Override
    public void add(Book book) {
        insert(new BookRow(book));
    }

    @Override
    public void save(Book book) {
        BookRow row = entities.find(BookRow.class, book.id());
        Instant firstActivated =
                book.everActivated() && row.firstActivatedAt == null ? Instant.now() : row.firstActivatedAt;
        boolean dirty = row.state != book.state()
                || !Objects.equals(row.realmId, book.realmId())
                || row.confirmedEpoch != book.confirmedEpoch()
                || !Objects.equals(row.firstActivatedAt, firstActivated);
        row.state = book.state();
        row.realmId = book.realmId();
        row.confirmedEpoch = book.confirmedEpoch();
        row.firstActivatedAt = firstActivated;
        advance(row, dirty);
    }

    @Override
    public Optional<Brand> brand(UUID tenantId, UUID id) {
        return current(BrandRow.class, id)
                .filter(row -> row.tenantId.equals(tenantId))
                .map(BrandRow::value);
    }

    @Override
    public void add(Brand brand) {
        insert(new BrandRow(brand));
    }

    @Override
    public Optional<DomainBinding> domain(UUID tenantId, UUID id) {
        return current(DomainRow.class, id)
                .filter(row -> row.tenantId.equals(tenantId))
                .map(DomainRow::value);
    }

    @Override
    public Optional<DomainBinding> lockDomain(UUID tenantId, UUID id) {
        lock("SELECT 1 FROM domain_binding WHERE id = :id AND tenant_id = :tenant", id, tenantId, true);
        return domain(tenantId, id);
    }

    @Override
    public void add(DomainBinding binding) {
        insert(new DomainRow(binding));
    }

    @Override
    public void save(DomainBinding binding) {
        entities.find(DomainRow.class, binding.id()).apply(binding);
        flush();
    }

    private <T> Optional<T> current(Class<T> type, UUID id) {
        entities.flush();
        T row = entities.find(type, id);
        if (row != null) {
            entities.refresh(row);
        }
        return Optional.ofNullable(row);
    }

    private void lock(String select, UUID id, UUID tenantId, boolean exclusive) {
        var statement = jdbc.sql(select + (exclusive ? " FOR NO KEY UPDATE" : " FOR SHARE"))
                .param("id", id);
        if (select.contains(":tenant")) {
            statement = statement.param("tenant", tenantId);
        }
        statement.query(Integer.class).optional();
    }

    private void advance(Object row, boolean dirty) {
        if (!dirty) {
            entities.lock(row, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        }
        entities.flush();
    }

    private void insert(Object row) {
        try {
            entities.persist(row);
        } catch (ConstraintViolationException refused) {
            throw refusal(refused);
        }
        flush();
    }

    private void flush() {
        try {
            entities.flush();
        } catch (ConstraintViolationException refused) {
            throw refusal(refused);
        }
    }

    private static RuntimeException refusal(ConstraintViolationException refused) {
        String name = refused.getConstraintName();
        if ("domain_binding_live_host".equals(name) || "domain_binding_live_claim".equals(name)) {
            return Problem.conflict("DOMAIN_IN_USE", "The host is not available");
        }
        if (name != null && name.endsWith("_pkey")) {
            return Problem.conflict("ALREADY_EXISTS", "The identifier is already used");
        }
        return refused;
    }

    @Entity(name = "TenantRow")
    @Table(name = "tenant")
    @DynamicUpdate
    static class TenantRow {

        @Id
        private UUID id;

        @Column(nullable = false, updatable = false)
        private String name;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private TenantState state;

        @Version
        @Column(nullable = false)
        private long version;

        @Column(name = "confirmed_epoch", nullable = false)
        private long confirmedEpoch;

        protected TenantRow() {}

        TenantRow(Tenant tenant) {
            id = tenant.id();
            name = tenant.name();
            state = tenant.state();
            version = tenant.version();
            confirmedEpoch = tenant.confirmedEpoch();
        }

        Tenant value() {
            return new Tenant(id, name, state, version, confirmedEpoch);
        }
    }

    @Entity(name = "OperatorRow")
    @Table(name = "operator")
    @DynamicUpdate
    static class OperatorRow {

        @Id
        private UUID id;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Column(nullable = false, updatable = false)
        private String name;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private PartyState state;

        @Version
        @Column(nullable = false)
        private long version;

        protected OperatorRow() {}

        OperatorRow(Operator operator) {
            id = operator.id();
            tenantId = operator.tenantId();
            name = operator.name();
            state = operator.state();
            version = operator.version();
        }

        Operator value() {
            return new Operator(tenantId, id, name, state, version);
        }
    }

    @Entity(name = "BookRow")
    @Table(name = "book")
    @DynamicUpdate
    static class BookRow {

        @Id
        private UUID id;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Column(nullable = false, updatable = false)
        private String name;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private BookState state;

        @Version
        @Column(nullable = false)
        private long version;

        @Column(name = "realm_id")
        private UUID realmId;

        @Column(name = "first_activated_at")
        private Instant firstActivatedAt;

        @Column(name = "confirmed_epoch", nullable = false)
        private long confirmedEpoch;

        protected BookRow() {}

        BookRow(Book book) {
            id = book.id();
            tenantId = book.tenantId();
            name = book.name();
            state = book.state();
            version = book.version();
            realmId = book.realmId();
            confirmedEpoch = book.confirmedEpoch();
        }

        Book value() {
            return new Book(tenantId, id, name, state, version, realmId, firstActivatedAt != null, confirmedEpoch);
        }
    }

    @Entity(name = "BrandRow")
    @Table(name = "brand")
    @DynamicUpdate
    static class BrandRow {

        @Id
        private UUID id;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Column(name = "book_id", nullable = false, updatable = false)
        private UUID bookId;

        @Column(nullable = false, updatable = false)
        private String name;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private PartyState state;

        @Version
        @Column(nullable = false)
        private long version;

        protected BrandRow() {}

        BrandRow(Brand brand) {
            id = brand.id();
            tenantId = brand.tenantId();
            bookId = brand.bookId();
            name = brand.name();
            state = brand.state();
            version = brand.version();
        }

        Brand value() {
            return new Brand(tenantId, bookId, id, name, state, version);
        }
    }

    /** Written only under its row lock, so its version is the one of the domain. */
    @Entity(name = "DomainRow")
    @Table(name = "domain_binding")
    @DynamicUpdate
    static class DomainRow {

        @Id
        private UUID id;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Column(nullable = false, updatable = false)
        private String host;

        @Column(name = "brand_id", updatable = false)
        private UUID brandId;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private DomainState state;

        @Column(nullable = false, updatable = false)
        private String challenge;

        @Column(nullable = false)
        private long version;

        @Column(name = "released_at")
        private Instant releasedAt;

        @Column(name = "last_checked_at")
        private Instant lastCheckedAt;

        @Column(name = "no_answer_since")
        private Instant noAnswerSince;

        @Column(name = "outage_since")
        private Instant outageSince;

        protected DomainRow() {}

        DomainRow(DomainBinding binding) {
            id = binding.id();
            tenantId = binding.tenantId();
            host = binding.host();
            brandId = binding.brandId();
            challenge = binding.challenge();
            apply(binding);
        }

        final void apply(DomainBinding binding) {
            state = binding.state();
            version = binding.version();
            releasedAt = binding.releasedAt();
            lastCheckedAt = binding.lastCheckedAt();
            noAnswerSince = binding.noAnswerSince();
            outageSince = binding.outageSince();
        }

        DomainBinding value() {
            return new DomainBinding(
                    tenantId,
                    id,
                    host,
                    brandId,
                    state,
                    challenge,
                    version,
                    releasedAt,
                    lastCheckedAt,
                    noAnswerSince,
                    outageSince);
        }
    }
}
