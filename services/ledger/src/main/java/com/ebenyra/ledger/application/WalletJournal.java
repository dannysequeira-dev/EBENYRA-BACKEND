package com.ebenyra.ledger.application;

import com.ebenyra.ledger.domain.PlayerCashMovement;
import java.util.UUID;

/** One player cash movement as the callers of the ledger see it. */
public record WalletJournal(UUID journalId, UUID operationId, String debit, String credit) {

    static WalletJournal of(PlayerCashMovement movement) {
        return new WalletJournal(
                movement.journalId(),
                movement.operationId(),
                movement.debit().toAmountString(),
                movement.credit().toAmountString());
    }
}
