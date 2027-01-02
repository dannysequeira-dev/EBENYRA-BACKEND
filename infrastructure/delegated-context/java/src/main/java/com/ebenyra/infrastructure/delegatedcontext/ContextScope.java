package com.ebenyra.infrastructure.delegatedcontext;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;

/**
 * The one scope of a context. A body or a query may name tenant and book; it has to equal this scope, with one
 * comparison for each kind. An owner of tenant data compares the tenant and asks for no book.
 */
public sealed interface ContextScope {

    record Platform() implements ContextScope {}

    record Tenant(UUID tenantId) implements ContextScope {}

    /** @param brandId where the request came in, or null; it gives no authority */
    record Book(UUID tenantId, UUID bookId, UUID brandId) implements ContextScope {}

    default void requirePlatform() {
        if (!(this instanceof Platform)) {
            throw Problem.forbidden();
        }
    }

    default void requireTenant(UUID tenantId) {
        if (!(this instanceof Tenant tenant && tenant.tenantId().equals(tenantId))) {
            throw Problem.forbidden();
        }
    }

    default void requireBook(UUID tenantId, UUID bookId) {
        if (!(this instanceof Book book
                && book.tenantId().equals(tenantId)
                && book.bookId().equals(bookId))) {
            throw Problem.forbidden();
        }
    }
}
