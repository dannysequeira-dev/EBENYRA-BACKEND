package com.ebenyra.infrastructure.outbox;

import tools.jackson.databind.JsonNode;

/** Where a relay sends a committed fact. It returns only when the fact is durably accepted. */
public interface FactSink {

    /** @param record what else the producer stored with the fact, such as its times and causation */
    void send(Inbox.Fact fact, JsonNode record);
}
