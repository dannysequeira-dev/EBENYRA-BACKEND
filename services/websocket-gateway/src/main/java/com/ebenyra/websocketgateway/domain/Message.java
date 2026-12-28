package com.ebenyra.websocketgateway.domain;

import java.time.Instant;
import java.util.List;

/** What the gateway says to a client. None of it is proof of anything: the reads are authoritative. */
public sealed interface Message {

    record Subscribed(String requestId, String subscriptionId, String cursor) implements Message {}

    /** Applies on top of {@code previousCursor}; a client that is not there reads the view again. */
    record Delta(String subscriptionId, String previousCursor, String cursor, String asOf, List<Change> changes)
            implements Message {
        public Delta {
            changes = List.copyOf(changes);
        }
    }

    /** Ticker entries that apply on top of {@code previousCursor}, each as S35 wrote it. */
    record Ticker(String subscriptionId, String previousCursor, String cursor, List<TickerEntry> entries)
            implements Message {
        public Ticker {
            entries = List.copyOf(entries);
        }
    }

    /** The subscription is over: read the view again and subscribe from its cursor. */
    record ResnapshotRequired(String subscriptionId) implements Message {}

    record Unsubscribed(String requestId, String subscriptionId) implements Message {}

    /** {@code subscriptionId} when a running subscription ends with an error. */
    record Refused(String requestId, String subscriptionId, String code) implements Message {}

    /** What is shown may be out of date: lock prices until a delta arrives. */
    record Stale() implements Message {}

    record Heartbeat(Instant at) implements Message {}
}
