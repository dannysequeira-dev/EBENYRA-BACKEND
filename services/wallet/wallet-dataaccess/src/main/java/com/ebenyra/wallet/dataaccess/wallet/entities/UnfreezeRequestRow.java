package com.ebenyra.wallet.dataaccess.wallet.entities;

import java.util.UUID;

/** An {@code unfreeze_request} row that nobody has approved. */
public record UnfreezeRequestRow(UUID id, long freezeSequence, String requestedBy) {}
