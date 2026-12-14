package com.ebenyra.wallet.domain.service.dto.response;

import java.time.Instant;
import java.util.UUID;

/** Authoritative spendability read from the primary database, never from a projection. */
public record WalletView(
        UUID walletId, UUID playerRef, String currency, String available, String held, long version, Instant asOf) {}
