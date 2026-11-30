package com.ebenyra.wallet.domain;

import com.ebenyra.money.Money;
import com.ebenyra.platform.core.Problem;
import java.util.UUID;

/** Funds set aside for one obligation. It ends exactly once, and its end accounts for all of it. */
public record Hold(UUID id, UUID walletId, Money amount, HoldState state) {

    HoldEnd capture(Money capture, Money release, UUID operationId) {
        requireActive();
        if (!capture.plus(release).equals(amount)) {
            throw Problem.conflict("HOLD_AMOUNT_MISMATCH", "Capture plus release must equal the hold");
        }
        return new HoldEnd(id, HoldState.CAPTURED, capture, release, operationId);
    }

    HoldEnd release(UUID operationId) {
        requireActive();
        return new HoldEnd(id, HoldState.RELEASED, Money.zero(amount.currency()), amount, operationId);
    }

    public void requireActive() {
        if (state != HoldState.ACTIVE) {
            throw Problem.conflict("HOLD_TERMINAL", "The hold already reached a terminal state");
        }
    }
}
