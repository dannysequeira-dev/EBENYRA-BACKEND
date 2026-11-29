package com.ebenyra.transactions;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.core.Scope;
import java.util.UUID;

/** A persisted monetary intent. Everything except the saga progress fields is immutable. */
public record Operation(
        UUID id,
        Scope scope,
        String caller,
        OperationType type,
        String idempotencyKey,
        String payloadHash,
        UUID walletId,
        UUID reservationId,
        UUID originalOperationId,
        UUID originalJournalId,
        Product product,
        CurrencyUnit currency,
        long amountMinor,
        long captureMinor,
        long creditMinor,
        UUID journalId,
        Step step,
        OperationStatus status,
        String statusReason,
        boolean recoveryBlocked,
        int attempts,
        long leaseEpoch) {

    public Money amount() {
        return Money.ofMinor(currency, amountMinor);
    }

    public Money capture() {
        return Money.ofMinor(currency, captureMinor);
    }

    public Money credit() {
        return Money.ofMinor(currency, creditMinor);
    }

    /** For reversals: positive when funds must be taken back from the wallet. */
    public long net() {
        return type == OperationType.REVERSE ? Math.subtractExact(creditMinor, captureMinor) : 0;
    }
}
