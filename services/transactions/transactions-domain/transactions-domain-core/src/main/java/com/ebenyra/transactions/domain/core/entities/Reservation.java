package com.ebenyra.transactions.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.SettlementTerms;
import java.util.UUID;

/** Funds set aside for a product until exactly one decision settles them. */
public record Reservation(
        UUID id,
        String caller,
        UUID walletId,
        Product product,
        CurrencyUnit currency,
        long amountMinor,
        ReservationState state,
        long version) {

    public Money stake() {
        return Money.ofMinor(currency, amountMinor);
    }

    public void requireAllows(OperationType finalization) {
        if (!product.allows(finalization)) {
            throw Problem.invalid("PRODUCT_NOT_ALLOWED", "The product does not support this operation");
        }
    }

    /**
     * The amounts of a decision. {@code stated} is the gross return of a win, the loss of a loss, and
     * null for payout and cancel.
     */
    public SettlementTerms terms(OperationType type, Money stated) {
        Money zero = Money.zero(currency);
        if (stated != null && !stated.currency().equals(currency)) {
            throw Problem.conflict("CURRENCY_MISMATCH", "The reservation holds another currency");
        }
        Money capture = type == OperationType.CANCEL ? zero : stake();
        Money credit = type == OperationType.FINALIZE_WIN ? required(stated) : zero;
        Money loss = type == OperationType.FINALIZE_LOSS ? required(stated) : zero;
        return new SettlementTerms(capture, credit, loss);
    }

    /** Partial loss is disabled (ADR-002). */
    public void requireFullLoss(Money loss) {
        if (!loss.equals(stake())) {
            throw Problem.invalid("PARTIAL_LOSS_DISABLED", "A loss must equal the reserved stake");
        }
    }

    private static Money required(Money amount) {
        if (amount == null) {
            throw Problem.invalid("INVALID_AMOUNT", "An amount is required");
        }
        return amount;
    }
}
