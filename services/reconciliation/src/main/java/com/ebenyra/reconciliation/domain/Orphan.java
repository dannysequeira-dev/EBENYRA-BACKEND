package com.ebenyra.reconciliation.domain;

import java.util.UUID;

/** Player cash lines that no wallet explains. {@code walletId} names the wallet in another currency. */
public record Orphan(UUID walletId, String accountRef, String currency, String detail) {}
