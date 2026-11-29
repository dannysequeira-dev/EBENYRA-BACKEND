package com.ebenyra.transactions;

import com.ebenyra.money.Money;
import com.ebenyra.platform.core.Scope;
import java.util.UUID;

/**
 * Mandatory eligibility, KYC and responsible gaming decision for a new money intent. It is not
 * consulted to finalize or cancel an existing obligation, which must remain settleable.
 */
public interface ProtectionGuard {

    /** Returns normally only when the intent is allowed; otherwise throws. */
    void requireAllowed(Scope scope, UUID walletId, OperationType type, Money amount);
}
