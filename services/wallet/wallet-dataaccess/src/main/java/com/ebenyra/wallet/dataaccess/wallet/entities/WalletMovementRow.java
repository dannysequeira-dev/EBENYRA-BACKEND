package com.ebenyra.wallet.dataaccess.wallet.entities;

import java.util.UUID;

/** A {@code wallet_movement} row, without its scope, wallet and resulting balance. */
public record WalletMovementRow(
        UUID id, String kind, long amountMinor, UUID holdId, UUID operationId, UUID journalId) {}
