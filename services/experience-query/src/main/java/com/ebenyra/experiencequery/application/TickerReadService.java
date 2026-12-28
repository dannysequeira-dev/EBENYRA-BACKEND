package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.application.port.TickerStore;
import com.ebenyra.experiencequery.domain.TickerEntry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Reads the ticker for staff. A cursor is bound to the book and its epoch and to no session. */
public class TickerReadService {

    private static final int PAGE = 200;
    // The newest entries are one answer through the public gateway.
    private static final int NEWEST = 50;

    private final TickerStore ticker;
    private final ProjectionStore view;
    private final SessionService sessions;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final boolean consumed;

    public TickerReadService(
            TickerStore ticker,
            ProjectionStore view,
            SessionService sessions,
            UnitOfWork transaction,
            Clock clock,
            boolean consumed) {
        this.ticker = ticker;
        this.view = view;
        this.sessions = sessions;
        this.transaction = transaction;
        this.clock = clock;
        this.consumed = consumed;
    }

    /**
     * @param publishedFollowed whether published changes are being written; when not, silence says nothing
     * @param tradingReadAt the last successful read of trading, absent when there was none
     */
    public record Latest(List<TickerEntry> entries, String cursor, boolean publishedFollowed, Instant tradingReadAt) {
        public Latest {
            entries = List.copyOf(entries);
        }
    }

    /** @param resnapshot read the newest entries again; the cursor cannot be continued */
    public record Page(boolean resnapshot, List<UUID> liveSessions, List<TickerEntry> entries, String cursor) {
        public Page {
            liveSessions = List.copyOf(liveSessions);
            entries = List.copyOf(entries);
        }
    }

    public Latest latest(Scope scope) {
        return transaction.snapshot(() -> {
            var stream = ticker.stream(scope);
            var entries = ticker.newest(scope, NEWEST);
            long at = entries.isEmpty()
                    ? stream.prunedThrough()
                    : entries.getLast().sequence();
            return new Latest(
                    entries,
                    cursor(scope, stream.epoch(), at),
                    consumed && view.readable(),
                    ticker.succeededAt(scope).orElse(null));
        });
    }

    /** One snapshot judges the sessions and reads, and gives entries only when one of them is live. */
    public Page read(Scope scope, List<UUID> staffSessions, String cursor) {
        Instant now = clock.instant();
        return transaction.snapshot(() -> {
            List<UUID> live = sessions.liveStaff(scope, staffSessions, now);
            var stream = ticker.stream(scope);
            long after = after(scope, stream, cursor);
            var head = ticker.newest(scope, 1);
            if (after
                    > (head.isEmpty() ? stream.prunedThrough() : head.getFirst().sequence())) {
                after = -1;
            }
            if (live.isEmpty() || after < 0) {
                return new Page(after < 0, live, List.of(), cursor);
            }
            var entries = ticker.after(scope, after, PAGE);
            long at = entries.isEmpty() ? after : entries.getLast().sequence();
            return new Page(false, live, entries, cursor(scope, stream.epoch(), at));
        });
    }

    private static String cursor(Scope scope, long epoch, long sequence) {
        return scope.bookId() + "." + epoch + "." + sequence;
    }

    /** The sequence the cursor stands at, or -1 when it cannot be continued. */
    private static long after(Scope scope, TickerStore.Stream stream, String cursor) {
        String[] parts = cursor.split("\\.", -1);
        if (parts.length != 3
                || !parts[0].equals(scope.bookId().toString())
                || !parts[1].equals(Long.toString(stream.epoch()))
                || !parts[2].matches("[0-9]{1,18}")) {
            return -1;
        }
        long sequence = Long.parseLong(parts[2]);
        return sequence < stream.prunedThrough() ? -1 : sequence;
    }
}
