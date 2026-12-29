package com.ebenyra.websocketgateway.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.websocketgateway.application.port.LiveViews;
import com.ebenyra.websocketgateway.domain.Change;
import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.Filter;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.Message;
import com.ebenyra.websocketgateway.domain.TickerPage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Keeps connected clients informed of their book. It holds nothing durable: a client that reconnects reads its view and
 * subscribes from the cursor of that read. Tenant and book are those of the session and no other.
 */
public final class LiveService {

    private static final int MAX_SUBSCRIPTIONS = 8;
    // Subscribers at one position share a read; a book's others wait for a later round.
    private static final int TICKER_READS_PER_ROUND = 4;
    // What S35 accepts.
    private static final int TICKER_CURSOR = 128;
    private static final int MESSAGES_PER_SECOND = 10;
    private static final Duration HEARTBEAT = Duration.ofSeconds(15);
    // Handshakes are not authenticated before S35 has judged the ticket, so only so many reach it.
    private static final int REDEMPTIONS_AT_ONCE = 4;
    private static final int REDEMPTIONS_PER_SECOND = 20;
    // Below the connection pool of S35, so that live delivery cannot take all of it from the reads.
    private static final int READS_AT_ONCE = 8;
    // A view that hangs holds its readers for the whole deadline; the rest hear soon that they are stale.
    private static final Duration READ_WAIT = Duration.ofSeconds(1);

    private final LiveViews views;
    private final Clock clock;
    private final Executor polling;
    private final int maxConnections;
    private final int maxPerBook;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final Map<Book, AtomicBoolean> tickers = new ConcurrentHashMap<>();
    private final Object admission = new Object();
    private final Semaphore redemptions = new Semaphore(REDEMPTIONS_AT_ONCE);
    private final Semaphore reads = new Semaphore(READS_AT_ONCE, true);
    private long redemptionSecond;
    private int redeemed;

    private record Subscription(Filter filter, String cursor) {}

    private record Book(UUID tenantId, UUID bookId) {}

    /** A ticker subscription of a staff connection. */
    private record Watcher(String connection, Connection one, String subscriptionId, Subscription subscription) {}

    private static final class Connection {
        private final LiveSession session;
        private final Client client;
        private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
        private final AtomicBoolean polling = new AtomicBoolean();
        private boolean stale;
        private Instant spoke;
        private Instant idleSince;
        private long second;
        private int received;
        private int opened;

        private Connection(LiveSession session, Client client, Instant now) {
            this.session = session;
            this.client = client;
            this.spoke = now;
            this.idleSince = now;
        }
    }

    public LiveService(LiveViews views, Clock clock, Executor polling, int maxConnections, int maxPerBook) {
        this.views = views;
        this.clock = clock;
        this.polling = polling;
        this.maxConnections = maxConnections;
        this.maxPerBook = maxPerBook;
    }

    /** The handshake. Refused here, before S35 is asked, when there is no room or too many are trying. */
    public LiveSession admit(String ticket) {
        if (connections.size() >= maxConnections || !withinRate() || !redemptions.tryAcquire()) {
            throw new Problem(ErrorKind.UNAVAILABLE, "BUSY", "No capacity; try again shortly", true);
        }
        try {
            return views.redeem(ticket).orElseThrow(Problem::notFound);
        } finally {
            redemptions.release();
        }
    }

    private synchronized boolean withinRate() {
        long second = clock.instant().getEpochSecond();
        redeemed = second == redemptionSecond ? redeemed + 1 : 1;
        redemptionSecond = second;
        return redeemed <= REDEMPTIONS_PER_SECOND;
    }

    /** Counted and added at once. A client refused here has spent its ticket and opens a new session. */
    public void connected(String connection, LiveSession session, Client client) {
        synchronized (admission) {
            long ofBook = connections.values().stream()
                    .filter(other -> other.session.bookId().equals(session.bookId())
                            && other.session.tenantId().equals(session.tenantId()))
                    .count();
            // A tenth of a book's places is kept for staff.
            int places = session.staff() ? maxPerBook : maxPerBook - maxPerBook / 10;
            int total = session.staff() ? maxConnections : maxConnections - maxConnections / 10;
            if (connections.size() < total && ofBook < places) {
                connections.put(connection, new Connection(session, client, clock.instant()));
                return;
            }
        }
        client.close(Client.Closing.TOO_MANY);
    }

    public void disconnected(String connection) {
        connections.remove(connection);
    }

    /** Whether one more message of this client is taken; one that floods is cut off. */
    public boolean heard(String connection) {
        Connection one = connections.get(connection);
        if (one == null) {
            return false;
        }
        synchronized (one) {
            long second = clock.instant().getEpochSecond();
            one.received = one.second == second ? one.received + 1 : 1;
            one.second = second;
            if (one.received <= MESSAGES_PER_SECOND) {
                return true;
            }
        }
        drop(connection, one, Client.Closing.PROTOCOL_VIOLATION);
        return false;
    }

    public void subscribe(
            String connection,
            String requestId,
            UUID tenantId,
            UUID bookId,
            String profileId,
            Filter filter,
            String cursor) {
        Connection one = connections.get(connection);
        if (one == null) {
            return;
        }
        if (!one.session.tenantId().equals(tenantId)
                || !one.session.bookId().equals(bookId)
                || profileId != null && !"MAIN".equals(profileId)
                || Filter.TICKER.equals(filter.channel()) != one.session.staff()) {
            one.client.send(new Message.Refused(requestId, null, "FORBIDDEN"));
        } else if (cursor == null
                || cursor.isEmpty()
                || cursor.length() > (Filter.TICKER.equals(filter.channel()) ? TICKER_CURSOR : 256)) {
            one.client.send(new Message.Refused(requestId, null, "INVALID_CURSOR"));
        } else if (one.subscriptions.size() >= MAX_SUBSCRIPTIONS) {
            one.client.send(new Message.Refused(requestId, null, "TOO_MANY_SUBSCRIPTIONS"));
        } else {
            String id;
            synchronized (one) {
                id = "s" + ++one.opened;
            }
            one.client.send(new Message.Subscribed(requestId, id, cursor));
            one.subscriptions.put(id, new Subscription(filter, cursor));
        }
    }

    public void unsubscribe(String connection, String requestId, String subscriptionId) {
        Connection one = connections.get(connection);
        if (one != null && subscriptionId != null && one.subscriptions.remove(subscriptionId) != null) {
            one.client.send(new Message.Unsubscribed(requestId, subscriptionId));
        } else if (one != null) {
            one.client.send(new Message.Refused(requestId, null, "NOT_FOUND"));
        }
    }

    public void refused(String connection, String requestId, String code) {
        Connection one = connections.get(connection);
        if (one != null) {
            one.client.send(new Message.Refused(requestId, null, code));
        }
    }

    /** One round: every connection that is not still being served is served on its own, so a slow one holds no other. */
    public void tick() {
        connections.values().stream()
                .filter(one -> one.session.staff())
                .map(one -> new Book(one.session.tenantId(), one.session.bookId()))
                .distinct()
                .forEach(this::watch);
        connections.forEach((id, one) -> {
            if (one.polling.compareAndSet(false, true)) {
                polling.execute(() -> {
                    try {
                        serve(id, one);
                    } finally {
                        one.polling.set(false);
                    }
                });
            }
        });
    }

    private void serve(String id, Connection one) {
        Instant now = clock.instant();
        if (!now.isBefore(one.session.expiresAt())) {
            drop(id, one, Client.Closing.SESSION_ENDED);
            return;
        }
        if (one.subscriptions.isEmpty()) {
            // Nothing asks S35 about it, so it would outlive a revoked session: it is closed instead.
            if (Duration.between(one.idleSince, now).compareTo(HEARTBEAT) >= 0) {
                drop(id, one, Client.Closing.IDLE);
                return;
            }
        } else {
            one.idleSince = now;
        }
        // Staff are told by the shared read of their book.
        if (one.session.staff()) {
            heartbeat(one, now);
            return;
        }
        // Subscriptions that stand at the same position share one read, whose answer is dropped before the next.
        Map<String, List<Map.Entry<String, Subscription>>> positions = one.subscriptions.entrySet().stream()
                .map(entry -> Map.entry(entry.getKey(), entry.getValue()))
                .collect(Collectors.groupingBy(entry -> entry.getValue().cursor()));
        boolean recovered = one.stale;
        for (var position : positions.entrySet()) {
            Optional<Changes> answer;
            try {
                answer = read(one.session.id(), position.getKey());
            } catch (Problem problem) {
                if (problem.kind() == ErrorKind.INVALID) {
                    position.getValue().forEach(entry -> {
                        one.subscriptions.remove(entry.getKey());
                        one.client.send(new Message.Refused(null, entry.getKey(), problem.code()));
                    });
                    continue;
                }
                if (!one.stale) {
                    one.stale = true;
                    one.client.send(new Message.Stale());
                }
                return;
            }
            if (answer.isEmpty()) {
                drop(id, one, Client.Closing.SESSION_ENDED);
                return;
            }
            // Shared by the watches of one position only: markets read before a change must not answer for it.
            Map<String, Optional<String>> offered = new HashMap<>();
            try {
                for (var entry : position.getValue()) {
                    tell(one, entry.getKey(), entry.getValue(), answer.get(), recovered, offered);
                }
            } catch (Problem problem) {
                // The position is kept, so that the prices are asked for again.
                if (!one.stale) {
                    one.stale = true;
                    one.client.send(new Message.Stale());
                }
                return;
            }
            // A later failure of this round is told again.
            one.stale = false;
        }
        heartbeat(one, now);
    }

    private static void heartbeat(Connection one, Instant now) {
        if (Duration.between(one.spoke, now).compareTo(HEARTBEAT) >= 0) {
            one.spoke = now;
            one.client.send(new Message.Heartbeat(now));
        }
    }

    private void watch(Book book) {
        AtomicBoolean reading = tickers.computeIfAbsent(book, key -> new AtomicBoolean());
        if (reading.compareAndSet(false, true)) {
            polling.execute(() -> {
                try {
                    tickerRound(book);
                } finally {
                    reading.set(false);
                }
            });
        }
    }

    private void tickerRound(Book book) {
        Map<String, List<Watcher>> positions = connections.entrySet().stream()
                .filter(entry -> entry.getValue().session.staff()
                        && entry.getValue().session.tenantId().equals(book.tenantId())
                        && entry.getValue().session.bookId().equals(book.bookId())
                        && clock.instant().isBefore(entry.getValue().session.expiresAt()))
                .flatMap(entry -> entry.getValue().subscriptions.entrySet().stream()
                        .map(one -> new Watcher(entry.getKey(), entry.getValue(), one.getKey(), one.getValue())))
                .collect(Collectors.groupingBy(watcher -> watcher.subscription().cursor()));
        // The newest position, where those that are caught up stand, is always read, so that nobody's old cursors
        // hold them back; the rest of the reads go to the furthest behind.
        var oldestFirst = positions.keySet().stream().sorted(LiveService::older).toList();
        if (oldestFirst.isEmpty()) {
            return;
        }
        Stream.concat(
                        Stream.of(oldestFirst.getLast()),
                        oldestFirst.stream().limit(oldestFirst.size() - 1L).limit(TICKER_READS_PER_ROUND - 1L))
                .forEach(position -> tickTo(book, position, positions.get(position)));
    }

    /** Cursors end in their place in the stream; one that does not is read first and judged by S35. */
    private static int older(String one, String other) {
        return Long.compare(place(one), place(other));
    }

    private static long place(String cursor) {
        String last = cursor.substring(cursor.lastIndexOf('.') + 1);
        return last.matches("[0-9]{1,18}") ? Long.parseLong(last) : 0;
    }

    private void tickTo(Book book, String cursor, List<Watcher> watchers) {
        List<UUID> sessions = watchers.stream()
                .map(watcher -> watcher.one().session.id())
                .distinct()
                .toList();
        TickerPage page;
        try {
            page = readTicker(book, sessions, cursor);
        } catch (Problem problem) {
            if (problem.kind() == ErrorKind.INVALID) {
                // A position that S35 refuses is not asked again.
                watchers.forEach(watcher -> {
                    if (watcher.one().subscriptions.remove(watcher.subscriptionId()) != null) {
                        watcher.one().client.send(new Message.Refused(null, watcher.subscriptionId(), problem.code()));
                    }
                });
                return;
            }
            watchers.stream().map(Watcher::one).distinct().forEach(one -> {
                if (!one.stale) {
                    one.stale = true;
                    one.client.send(new Message.Stale());
                }
            });
            return;
        }
        for (Watcher watcher : watchers) {
            Connection one = watcher.one();
            if (page.resnapshot()) {
                if (one.subscriptions.remove(watcher.subscriptionId()) != null) {
                    one.client.send(new Message.ResnapshotRequired(watcher.subscriptionId()));
                }
            } else if (!page.liveSessions().contains(one.session.id())) {
                drop(watcher.connection(), one, Client.Closing.SESSION_ENDED);
            } else {
                boolean recovered = one.stale;
                one.stale = false;
                var held = watcher.subscription();
                if ((!page.cursor().equals(cursor) || recovered)
                        && one.subscriptions.replace(
                                watcher.subscriptionId(), held, new Subscription(held.filter(), page.cursor()))) {
                    one.client.send(new Message.Ticker(
                            watcher.subscriptionId(),
                            cursor,
                            page.cursor(),
                            held.filter().ticks(page.entries())));
                }
            }
        }
    }

    /** Takes a turn like every other read, so that the ticker cannot take all of S35's connections. */
    private TickerPage readTicker(Book book, List<UUID> sessions, String cursor) {
        boolean turn;
        try {
            turn = reads.tryAcquire(READ_WAIT.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            turn = false;
        }
        if (!turn) {
            throw new Problem(ErrorKind.UNAVAILABLE, "BUSY", "No turn to read; try again", true);
        }
        try {
            return views.ticker(book.tenantId(), book.bookId(), sessions, cursor);
        } finally {
            reads.release();
        }
    }

    private Optional<Changes> read(UUID session, String cursor) {
        return inTurn(() -> views.changes(session, cursor));
    }

    private <T> T inTurn(Supplier<T> reading) {
        boolean turn;
        try {
            turn = reads.tryAcquire(READ_WAIT.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            turn = false;
        }
        if (!turn) {
            throw new Problem(ErrorKind.UNAVAILABLE, "BUSY", "No turn to read; try again", true);
        }
        try {
            return reading.get();
        } finally {
            reads.release();
        }
    }

    private void tell(
            Connection one,
            String id,
            Subscription subscription,
            Changes changes,
            boolean recovered,
            Map<String, Optional<String>> offered) {
        if (changes.resnapshot()) {
            one.subscriptions.remove(id);
            one.client.send(new Message.ResnapshotRequired(id));
            return;
        }
        if (changes.cursor().equals(subscription.cursor()) && !recovered) {
            return;
        }
        List<Change> selected = subscription.filter().select(changes.changes());
        if (Filter.MARKETS.equals(subscription.filter().channel())) {
            selected = selected.stream()
                    .map(change -> change.event() == null
                            ? change
                            : change.with(
                                    offered.computeIfAbsent(change.eventId(), event -> markets(one.session.id(), event))
                                            .orElse(null)))
                    .toList();
        }
        // Gone if it was unsubscribed meanwhile.
        if (one.subscriptions.replace(id, subscription, new Subscription(subscription.filter(), changes.cursor()))) {
            // Sent also when nothing matches, so that the cursor moves without a gap.
            one.client.send(new Message.Delta(id, subscription.cursor(), changes.cursor(), changes.asOf(), selected));
        }
    }

    private Optional<String> markets(UUID session, String eventId) {
        return inTurn(() -> views.markets(session, eventId));
    }

    private void drop(String id, Connection one, Client.Closing why) {
        connections.remove(id);
        one.client.close(why);
    }
}
