package com.ebenyra.wallet.domain.core.policies;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.UUID;

/**
 * A player has one wallet per currency in a book, so its identity is derived from exactly that
 * (ADR-019). A wallet opened again after a restore keeps the identity that other records cite.
 */
public final class WalletIdentity {

    private WalletIdentity() {}

    public static UUID of(Scope scope, UUID playerRef, CurrencyUnit currency) {
        return DerivedId.of("wallet/1", scope.tenantId(), scope.bookId(), playerRef, currency.code());
    }
}
