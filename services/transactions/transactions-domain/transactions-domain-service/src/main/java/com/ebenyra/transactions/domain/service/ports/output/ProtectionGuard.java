package com.ebenyra.transactions.domain.service.ports.output;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import java.util.UUID;

/**
 * Mandatory eligibility, KYC and responsible gaming decision for a new money intent. It is not
 * consulted to finalize or cancel an existing obligation, which must remain settleable.
 */
public interface ProtectionGuard {

    sealed interface Verdict {

        record Allowed() implements Verdict {}

        /** A retryable refusal is not a verdict about the intent and is never persisted. */
        record Refused(ErrorKind kind, String code, String message, boolean retryable) implements Verdict {}
    }

    Verdict check(Scope scope, UUID walletId, OperationType type, Money amount);
}
