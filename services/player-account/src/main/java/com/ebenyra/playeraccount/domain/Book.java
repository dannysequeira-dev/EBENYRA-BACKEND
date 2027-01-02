package com.ebenyra.playeraccount.domain;

import java.util.UUID;

/** A book as S01 states it now. */
public record Book(
        UUID tenantId, UUID bookId, UUID realmId, String usableState, boolean confirmed, boolean registration) {

    public boolean open() {
        return "ACTIVE".equals(usableState) && confirmed && registration && realmId != null;
    }
}
