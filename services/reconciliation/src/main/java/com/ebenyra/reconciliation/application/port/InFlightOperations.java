package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.Obligations;
import com.ebenyra.reconciliation.domain.OpenOperations;
import java.util.UUID;

/** The money operations of a wallet that have not ended. */
public interface InFlightOperations {

    OpenOperations open(Scope scope, UUID walletId);

    /** What the wallet must hold according to Transactions. */
    Obligations obligations(Scope scope, UUID walletId, CurrencyUnit currency);
}
