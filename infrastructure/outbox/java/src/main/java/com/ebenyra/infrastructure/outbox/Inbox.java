package com.ebenyra.infrastructure.outbox;

import com.ebenyra.common.domain.identity.RequestHash;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * The transactional inbox of a consumer (ADR-024 D3). It is called inside the local transaction that applies the
 * effect, so that the receipt and the effect commit or roll back together; the delivery is acknowledged only after
 * that commit.
 *
 * <p>A fact is known by its identifier and by its natural key. The same content under either is a duplicate, whatever
 * identifier carries it. Other content under either is a conflict: it is stored as evidence, nothing is applied, and
 * the aggregate stays quarantined. The content hash is computed here from the fact itself, never taken from the sender.
 *
 * <p>One transaction receives one delivery: the lock of an aggregate is held until the transaction ends.
 */
public class Inbox {

    private static final Logger LOG = LoggerFactory.getLogger(Inbox.class);

    /** The evidence that is kept for one aggregate; later conflicting deliveries are refused without a new row. */
    private static final int EVIDENCE_LIMIT = 20;

    /** The part of a conflicting fact that is kept; its hash covers all of it. */
    private static final int EVIDENCE_CHARACTERS = 65_536;

    /** What the caller does with the delivery: apply it, or acknowledge it without any effect. */
    public enum Verdict {
        APPLY,
        DUPLICATE,
        CONFLICT
    }

    /** A received fact. The book is null for a fact that belongs to a whole tenant. */
    public record Fact(
            UUID eventId,
            String producer,
            String eventType,
            int schemaVersion,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            UUID tenantId,
            UUID bookId,
            JsonNode payload) {}

    /**
     * Which facts of one producer exclude each other at one version of an aggregate. A consumer states it for every
     * producer that it accepts, because the producer alone knows it: two excluding facts that are applied as if they
     * were independent are the contradiction that a restored owner can produce.
     */
    public static final class Slots {

        private final boolean onePerVersion;
        private final Map<String, String> shared;

        private Slots(boolean onePerVersion, Map<String, String> shared) {
            this.onePerVersion = onePerVersion;
            this.shared = shared;
        }

        /** The producer states one fact per version of an aggregate, whatever its type. */
        public static Slots oneFactPerVersion() {
            return new Slots(true, Map.of());
        }

        /**
         * The producer may state several facts at one version, one per type, except for the types given here, each
         * mapped to the slot that it shares with those it excludes.
         */
        public static Slots perType(Map<String, String> excluding) {
            return new Slots(false, Map.copyOf(excluding));
        }

        private String of(String eventType) {
            return onePerVersion ? "*" : shared.getOrDefault(eventType, eventType);
        }
    }

    private record Stored(String contentHash) {}

    private final JdbcClient jdbc;
    private final String consumer;
    private final Map<String, Slots> producers;

    /**
     * @param consumer the name of the consumer, with the generation of its projection; a rebuild after a quarantine
     *     starts a new generation and keeps the evidence of the old one
     * @param producers the producers that this consumer accepts; a fact of any other one is refused
     */
    public Inbox(JdbcClient jdbc, String consumer, Map<String, Slots> producers) {
        this.jdbc = jdbc;
        this.consumer = consumer;
        this.producers = Map.copyOf(producers);
    }

    public Verdict receive(Fact fact) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("An inbox receipt must share the transaction of its effect");
        }
        Slots slots = producers.get(fact.producer());
        if (slots == null) {
            throw new IllegalArgumentException(consumer + " accepts no facts of " + fact.producer());
        }
        // One delivery of an aggregate at a time, so that a conflict is seen by every later delivery.
        String isolation = jdbc.sql("""
                        SELECT current_setting('transaction_isolation')
                        FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) locked""")
                .param("key", consumer + "/" + fact.producer() + "/" + fact.aggregateId())
                .query(String.class)
                .single();
        // A snapshot taken before the lock was granted would not show what the other delivery committed.
        if (!"read committed".equals(isolation)) {
            throw new IllegalStateException("The inbox needs a READ COMMITTED transaction, not " + isolation);
        }
        String slot = slots.of(fact.eventType());
        String content = canonical(fact);
        String hash = RequestHash.of(content);

        List<Stored> known = known(fact, slot);
        if (known.isEmpty()) {
            if (quarantined(fact.producer(), fact.aggregateId())) {
                return conflict(fact, slot, content, hash);
            }
            if (insert(fact, slot, hash)) {
                return Verdict.APPLY;
            }
            // The identifier was taken meanwhile by a delivery for another aggregate.
            known = known(fact, slot);
        }
        if (known.isEmpty()
                || known.stream().anyMatch(stored -> !stored.contentHash().equals(hash))) {
            return conflict(fact, slot, content, hash);
        }
        jdbc.sql("""
                        UPDATE inbox_message SET deliveries = deliveries + 1
                        WHERE consumer = :consumer AND (event_id = :eventId OR (producer = :producer
                            AND aggregate_id = :aggregateId AND fact_slot = :slot AND aggregate_version = :version))""").params(key(fact, slot)).update();
        LOG.info("Duplicate delivery of {} {} to {}", fact.eventType(), fact.eventId(), consumer);
        return Verdict.DUPLICATE;
    }

    /** True when a conflicting fact of this aggregate was seen; what was projected from it is not trustworthy. */
    public boolean quarantined(String producer, UUID aggregateId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM inbox_conflict
                            WHERE consumer = :consumer AND producer = :producer AND aggregate_id = :aggregateId)""")
                .param("consumer", consumer)
                .param("producer", producer)
                .param("aggregateId", aggregateId)
                .query(Boolean.class)
                .single();
    }

    private List<Stored> known(Fact fact, String slot) {
        return jdbc.sql("""
                        SELECT content_hash FROM inbox_message
                        WHERE consumer = :consumer AND (event_id = :eventId OR (producer = :producer
                            AND aggregate_id = :aggregateId AND fact_slot = :slot AND aggregate_version = :version))""")
                .params(key(fact, slot))
                .query((row, number) -> new Stored(row.getString("content_hash")))
                .list();
    }

    private Map<String, Object> key(Fact fact, String slot) {
        return Map.of(
                "consumer",
                consumer,
                "eventId",
                fact.eventId(),
                "producer",
                fact.producer(),
                "aggregateId",
                fact.aggregateId(),
                "slot",
                slot,
                "version",
                fact.aggregateVersion());
    }

    private boolean insert(Fact fact, String slot, String hash) {
        return jdbc.sql("""
                        INSERT INTO inbox_message (consumer, event_id, producer, aggregate_id, fact_slot,
                            aggregate_version, content_hash)
                        VALUES (:consumer, :eventId, :producer, :aggregateId, :slot, :version, :hash)
                        ON CONFLICT DO NOTHING""").params(key(fact, slot)).param("hash", hash).update() == 1;
    }

    private Verdict conflict(Fact fact, String slot, String content, String hash) {
        LOG.error(
                "Conflicting fact {} {} of aggregate {} quarantined by {}",
                fact.eventType(),
                fact.eventId(),
                fact.aggregateId(),
                consumer);
        jdbc.sql("""
                        INSERT INTO inbox_conflict (consumer, event_id, content_hash, producer, aggregate_id,
                            fact_slot, aggregate_version, content)
                        SELECT :consumer, :eventId, :hash, :producer, :aggregateId, :slot, :version,
                            left(:content, :bytes)
                        WHERE (SELECT count(*) FROM inbox_conflict WHERE consumer = :consumer
                            AND producer = :producer AND aggregate_id = :aggregateId) < :limit
                        ON CONFLICT DO NOTHING""")
                .params(key(fact, slot))
                .param("hash", hash)
                .param("content", content)
                .param("limit", EVIDENCE_LIMIT)
                .param("bytes", EVIDENCE_CHARACTERS)
                .update();
        return Verdict.CONFLICT;
    }

    /**
     * Everything that the fact states, and nothing about its delivery: the identifier, the correlation and the times
     * may differ between two writes of one fact. Object members are ordered by name, so that the encoding of the
     * sender does not matter.
     */
    private static String canonical(Fact fact) {
        StringBuilder payload = new StringBuilder();
        ordered(fact.payload(), payload);
        String header = RequestHash.of(
                fact.producer(),
                fact.eventType(),
                fact.schemaVersion(),
                fact.aggregateType(),
                fact.aggregateId(),
                fact.aggregateVersion(),
                fact.tenantId(),
                fact.bookId());
        return header + payload;
    }

    private static void ordered(JsonNode node, StringBuilder text) {
        if (node.isObject()) {
            Map<String, JsonNode> members = new TreeMap<>();
            node.properties().forEach(member -> members.put(member.getKey(), member.getValue()));
            text.append('{');
            members.forEach((name, value) -> {
                text.append(name.length()).append(':').append(name).append('=');
                ordered(value, text);
                text.append(',');
            });
            text.append('}');
        } else if (node.isArray()) {
            text.append('[');
            node.forEach(element -> {
                ordered(element, text);
                text.append(',');
            });
            text.append(']');
        } else {
            // A binary floating point number has already lost digits that could tell two facts apart.
            if (node.isDouble() || node.isFloat()) {
                throw new IllegalArgumentException("A fact states a decimal as a string or as an exact number");
            }
            text.append(node);
        }
    }
}
