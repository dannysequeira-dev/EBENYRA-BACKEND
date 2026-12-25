package com.ebenyra.infrastructure.messaging;

import com.ebenyra.infrastructure.outbox.Inbox;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The record on a topic: the stored fact as it is (ADR-028). */
final class FactEnvelope {

    private FactEnvelope() {}

    static String key(Inbox.Fact fact) {
        return fact.tenantId() + "/" + fact.aggregateId();
    }

    static String write(JsonMapper json, Inbox.Fact fact, JsonNode record) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", fact.eventId());
        envelope.put("producer", fact.producer());
        envelope.put("eventType", fact.eventType());
        envelope.put("schemaVersion", fact.schemaVersion());
        envelope.put("aggregateType", fact.aggregateType());
        envelope.put("aggregateId", fact.aggregateId());
        envelope.put("aggregateVersion", fact.aggregateVersion());
        envelope.put("tenantId", fact.tenantId());
        envelope.put("bookId", fact.bookId());
        // Times, causation, actor and payload hash, as far as the producer stored them.
        envelope.put("record", record);
        envelope.put("payload", fact.payload());
        return json.writeValueAsString(envelope);
    }

    /** Throws when the record is not a fact of this shape. */
    static ReceivedFact read(JsonMapper json, String record) {
        JsonNode node = json.readTree(record);
        if (!node.path("payload").isObject()
                || !node.path("schemaVersion").isInt()
                || !node.path("aggregateVersion").isIntegralNumber()) {
            throw new IllegalArgumentException("The record is no fact");
        }
        return new ReceivedFact(
                uuid(node, "eventId"),
                text(node, "producer"),
                text(node, "eventType"),
                node.path("schemaVersion").asInt(),
                text(node, "aggregateType"),
                uuid(node, "aggregateId"),
                node.path("aggregateVersion").asLong(),
                uuid(node, "tenantId"),
                node.path("bookId").isNull() ? null : uuid(node, "bookId"),
                node.get("payload"));
    }

    private static UUID uuid(JsonNode node, String name) {
        return UUID.fromString(text(node, name));
    }

    private static String text(JsonNode node, String name) {
        String text = node.path(name).asString("");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("A fact states its " + name);
        }
        return text;
    }
}
