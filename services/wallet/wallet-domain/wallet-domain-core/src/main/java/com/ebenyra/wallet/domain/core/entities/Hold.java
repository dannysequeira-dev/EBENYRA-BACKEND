package com.ebenyra.wallet.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.core.valueobjects.HoldEnd;
import com.ebenyra.wallet.domain.core.valueobjects.HoldState;
import java.util.UUID;

/** Funds set aside for one obligation. It ends exactly once, and its end accounts for all of it. */
public record Hold(UUID id, UUID walletId, Money amount, HoldState state, UUID decidedBy) {

    HoldEnd capture(Money capture, Money release, UUID operationId) {
        requireActive();
        requireDecidableBy(operationId);
        if (!capture.plus(release).equals(amount)) {
            throw Problem.conflict("HOLD_AMOUNT_MISMATCH", "Capture plus release must equal the hold");
        }
        return new HoldEnd(id, HoldState.CAPTURED, capture, release, operationId);
    }

    HoldEnd release(UUID operationId) {
        requireActive();
        requireDecidableBy(operationId);
        return new HoldEnd(id, HoldState.RELEASED, Money.zero(amount.currency()), amount, operationId);
    }

    /**
     * One operation decides a hold. Once an operation has taken the decision, which it does before it
     * journals anything, no other operation may end the hold.
     */
    boolean isDecidableBy(UUID operationId) {
        return decidedBy == null || decidedBy.equals(operationId);
    }

    void requireDecidableBy(UUID operationId) {
        if (!isDecidableBy(operationId)) {
            throw Problem.conflict("HOLD_DECIDED", "Another operation decides this hold");
        }
    }

    public void requireActive() {
        if (state != HoldState.ACTIVE) {
            throw Problem.conflict("HOLD_TERMINAL", "The hold already reached a terminal state");
        }
    }
}
