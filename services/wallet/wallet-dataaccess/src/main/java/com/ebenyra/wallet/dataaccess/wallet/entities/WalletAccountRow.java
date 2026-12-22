package com.ebenyra.wallet.dataaccess.wallet.entities;

import java.util.UUID;

/** A {@code wallet_account} row, without its scope. */
public record WalletAccountRow(
        UUID id,
        UUID playerRef,
        String currency,
        long availableMinor,
        long heldMinor,
        String status,
        String frozenReason,
        long freezeSequence,
        long version) {}
