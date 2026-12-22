package com.ebenyra.wallet.dataaccess.wallet.entities;

import java.util.UUID;

/** What the terminal transition of a hold writes into its {@code fund_hold} row. */
public record HoldEndRow(UUID holdId, String state, long capturedMinor, long releasedMinor, UUID operationId) {}
