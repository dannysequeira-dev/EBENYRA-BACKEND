package com.ebenyra.wallet.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.core.entities.Hold;
import com.ebenyra.wallet.domain.core.entities.Movement;
import com.ebenyra.wallet.domain.core.valueobjects.OperationEffects;
import java.util.List;
import java.util.UUID;

/** The read side used by reconciliation. It makes no decision. */
public interface WalletHistory {

    /** Wallet identifiers of a scope in a stable order, for paging. */
    List<UUID> walletIds(Scope scope, UUID after, int limit);

    /** Every hold of the wallet, in identifier order. */
    List<Hold> holds(UUID walletId, CurrencyUnit currency);

    /** Permanent movements in identifier order, after the given one. */
    List<Movement> permanentMovements(UUID walletId, CurrencyUnit currency, UUID after, int limit);

    /** Every operation that has an effect on the wallet, in identifier order. */
    List<OperationEffects> operationEffects(Scope scope, UUID walletId);
}
