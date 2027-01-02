package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Who is responsible for standing work. Append-only; the newest entry of a version counts. */
public interface ResponsibilityStore {

    /**
     * @param person null when the work waits for takeover, and then {@code cause} says why
     * @param digest of the content that the person reviewed, only for a takeover
     */
    record Entry(
            long sequence,
            String person,
            UUID decisionId,
            String cause,
            String digest,
            String reason,
            Instant recordedAt) {}

    Optional<Entry> latest(Scope scope, Work work);

    /** False when another entry took the sequence first. */
    boolean claim(Scope scope, Work work, Entry entry);
}
