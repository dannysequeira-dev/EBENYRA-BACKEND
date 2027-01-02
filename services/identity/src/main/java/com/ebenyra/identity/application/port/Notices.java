package com.ebenyra.identity.application.port;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The durable outbox of security notices. A notice is written in the transaction of the change that causes it. */
public interface Notices {

    record Due(UUID id, String recipient, Mailer.Kind kind, String host) {}

    /** @param priority 0 is sent first */
    void queue(UUID subjectId, Mailer.Kind kind, String host, int priority, Instant now);

    /**
     * Takes notices that are due, at most {@code perTenant} of one tenant, and moves their next attempt ahead. A notice
     * of a subject that has no address any more is closed.
     */
    List<Due> claim(Instant now, int perTenant, int limit);

    void sent(UUID id, Instant now);

    /** The age of the oldest notice that was not sent; zero when there is none. */
    Duration oldestPending(Instant now);
}
