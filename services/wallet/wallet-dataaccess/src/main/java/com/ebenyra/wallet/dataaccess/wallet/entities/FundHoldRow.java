package com.ebenyra.wallet.dataaccess.wallet.entities;

import java.util.UUID;

/** A {@code fund_hold} row with the operation of its {@code hold_decision}, without its scope. */
public record FundHoldRow(UUID holdId, UUID walletId, long amountMinor, String state, UUID decidedBy) {}
