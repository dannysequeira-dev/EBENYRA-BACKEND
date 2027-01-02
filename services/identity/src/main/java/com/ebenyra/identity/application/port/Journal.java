package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The security epoch, the ordered facts and the audit, all in the transaction of the change. */
public interface Journal {

    /**
     * @param imported the epoch up to which what S01 holds was imported
     * @param restoredPosition the last fact that the store held when the epoch was opened
     */
    record Epochs(long security, long opened, long imported, long restoredPosition) {}

    record Fact(
            String type,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            UUID tenantId,
            String actorKind,
            String actorId,
            String presenter,
            Map<String, String> payload,
            long epoch,
            Instant at) {
        public Fact {
            payload = Map.copyOf(payload);
        }
    }

    record Audit(
            String actorKind,
            String actorId,
            String presenter,
            UUID realmId,
            String target,
            String operation,
            boolean done,
            String reason,
            long epoch,
            String correlation,
            String source,
            Instant at) {}

    Epochs epochs();

    /** As {@link #epochs()}, holding the epoch until the transaction ends. */
    Epochs lockEpochs();

    /** Holds the epoch against every other transaction. */
    Epochs lockEpochsForOpening();

    void opened(long epoch);

    void imported(long epoch);

    void fact(Fact fact);

    void audit(Audit audit);

    /** A fact as stored, for readers. */
    record Stored(
            long position,
            UUID eventId,
            String type,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            UUID tenantId,
            String actorKind,
            String actorId,
            String presenter,
            String payload,
            long epoch,
            Instant occurredAt) {}

    List<Stored> factsAfter(long position, int limit);

    /** The position of the last fact; 0 before the first. */
    long factHead();

    /** Chains the facts that are not chained yet, under the lock of the fact head. */
    void seal();

    /** The last number of the security chain; 0 before the first. */
    long chainHead();

    Optional<String> chainDigest(long number);
}
