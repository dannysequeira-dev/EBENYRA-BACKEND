package com.ebenyra.websocketgateway.domain;

import java.util.List;
import java.util.UUID;

/** One read of a book's ticker: which of the asked sessions are live, and the entries after the cursor. */
public record TickerPage(boolean resnapshot, List<UUID> liveSessions, List<TickerEntry> entries, String cursor) {
    public TickerPage {
        liveSessions = List.copyOf(liveSessions);
        entries = List.copyOf(entries);
    }
}
