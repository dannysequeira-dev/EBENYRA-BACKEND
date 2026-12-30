package com.ebenyra.tenancypolicy.domain;

import java.util.UUID;

/**
 * A book of one tenant.
 *
 * @param realmId the player realm, null until assigned and fixed after the first activation
 * @param everActivated true once the book was activated, and stays true
 */
public record Book(
        UUID tenantId,
        UUID id,
        String name,
        BookState state,
        long version,
        UUID realmId,
        boolean everActivated,
        long confirmedEpoch) {

    public Book with(BookState next, long epoch) {
        return new Book(
                tenantId, id, name, next, version + 1, realmId, everActivated || next == BookState.ACTIVE, epoch);
    }

    public Book touched() {
        return new Book(tenantId, id, name, state, version + 1, realmId, everActivated, confirmedEpoch);
    }

    public Book withRealm(UUID realm) {
        return new Book(tenantId, id, name, state, version + 1, realm, everActivated, confirmedEpoch);
    }
}
