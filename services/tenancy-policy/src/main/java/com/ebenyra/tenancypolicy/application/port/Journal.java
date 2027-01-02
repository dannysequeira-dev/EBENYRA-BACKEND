package com.ebenyra.tenancypolicy.application.port;

import com.ebenyra.tenancypolicy.domain.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Command receipts, facts, audit records and the chained directory, all in the transaction of the change. */
public interface Journal {

    record Stored(boolean pending, Map<String, String> body) {
        public Stored {
            body = Map.copyOf(body);
        }
    }

    record Fact(
            String type,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            UUID tenantId,
            Map<String, String> payload) {
        public Fact {
            payload = Map.copyOf(payload);
        }
    }

    record Head(long epoch, long position, String digest) {}

    record Entry(long position, String recordType, UUID recordId, Map<String, String> record, String digest) {
        public Entry {
            record = Map.copyOf(record);
        }
    }

    /** One record to append, with the digest that it follows. */
    record Appended(Entry entry, UUID tenantId, String previousDigest) {}

    /** Claims the key, or returns the answer of the command that claimed it with the same payload. */
    Optional<Stored> claim(String scope, UUID tenantId, String key, String requestHash);

    void complete(String scope, String key, Stored answer);

    void fact(Fact fact, String actor, String causation);

    void audit(UUID tenantId, Principal actor, String operation, String reason, Map<String, String> outcome);

    Head head();

    /** Holds the head until the transaction ends, so that positions become visible in commit order. */
    Head lockHead();

    void startEpoch(long epoch, String origin);

    /** Appends the records in one write and moves the head to {@code after}. */
    void append(Head after, List<Appended> records);

    List<Entry> entries(long epoch, long after, long until, int limit);

    Optional<String> digestAt(long epoch, long position);

    Optional<Entry> latest(long epoch, String recordType, UUID recordId);
}
