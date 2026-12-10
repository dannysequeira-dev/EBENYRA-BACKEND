package com.ebenyra.transactions.application.port;

import com.ebenyra.transactions.domain.MoneyOperation;
import com.ebenyra.transactions.domain.OwnerAnswer;
import com.ebenyra.transactions.domain.Step;

/**
 * What the owners of the steps hold for the original command key of a step, read only (ADR-024). It reads the
 * receipt that the Wallet stored, or the journal that the Ledger created, for the operation and the intent of the
 * operation. It never sends an effect, writes nothing and is idempotent. Never called inside a transaction.
 */
public interface OwnerReceipts {

    /**
     * The answer of the owner of the step. A failure to answer is an {@link OwnerAnswer.Unavailable}, never an
     * exception.
     */
    OwnerAnswer read(MoneyOperation operation, Step step);
}
