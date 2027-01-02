package com.ebenyra.playeraccount.application.port;

import java.time.Instant;
import java.util.UUID;

/** The tenant of a transaction for row-level security, the clock of the database and the epoch. */
public interface TransactionContext {

    /** @param opened the epoch that was last opened */
    record Epochs(long security, long opened) {}

    void tenant(UUID tenantId);

    void platform();

    Instant now();

    Epochs epochs();

    /** As {@link #epochs()}, holding the epoch until the transaction ends. */
    Epochs lockEpochs();

    void opened(long epoch);
}
