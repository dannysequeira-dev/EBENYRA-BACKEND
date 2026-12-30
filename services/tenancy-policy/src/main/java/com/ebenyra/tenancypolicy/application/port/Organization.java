package com.ebenyra.tenancypolicy.application.port;

import com.ebenyra.tenancypolicy.domain.Book;
import com.ebenyra.tenancypolicy.domain.Brand;
import com.ebenyra.tenancypolicy.domain.DomainBinding;
import com.ebenyra.tenancypolicy.domain.Operator;
import com.ebenyra.tenancypolicy.domain.Tenant;
import java.util.Optional;
import java.util.UUID;

/**
 * The aggregates. A read is the current row. A lock holds the row until the transaction ends and then reads it: shared
 * for a condition of a command, exclusive for what the command changes.
 */
public interface Organization {

    Optional<Tenant> tenant(UUID tenantId);

    Optional<Tenant> lockTenant(UUID tenantId, boolean exclusive);

    void add(Tenant tenant);

    void save(Tenant tenant);

    Optional<Operator> operator(UUID tenantId, UUID id);

    Optional<Operator> lockOperator(UUID tenantId, UUID id, boolean exclusive);

    void add(Operator operator);

    void save(Operator operator);

    Optional<Book> book(UUID tenantId, UUID id);

    Optional<Book> lockBook(UUID tenantId, UUID id);

    void add(Book book);

    void save(Book book);

    Optional<Brand> brand(UUID tenantId, UUID id);

    void add(Brand brand);

    Optional<DomainBinding> domain(UUID tenantId, UUID id);

    Optional<DomainBinding> lockDomain(UUID tenantId, UUID id);

    void add(DomainBinding binding);

    void save(DomainBinding binding);
}
