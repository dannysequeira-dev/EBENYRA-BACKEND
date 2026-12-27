package com.ebenyra.websocketgateway.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.websocketgateway.application.port.LiveViews;
import com.ebenyra.websocketgateway.domain.Changes;
import com.ebenyra.websocketgateway.domain.Filter;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.Message;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Keeps connected clients informed of their book. It holds nothing durable: a client that reconnects reads its view and
 * subscribes from the cursor of that read. Tenant and book are those of the session and no other.
 */
public final class LiveService {

    private static final int MAX_SUBSCRIPTIONS = 8;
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
    private final Object admission = new Object();
    private final Semaphore redemptions = new Semaphore(REDEMPTIONS_AT_ONCE);
    private final Semaphore reads = new Semaphore(READS_AT_ONCE, true);
    private long redemptionSecond;
    private int redeemed;

    private record Subscription(Filter filter, String cursor) {}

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
            if (connections.size() < maxConnections && ofBook < maxPerBook) {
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
                || profileId != null && !"MAIN".equals(profileId)) {
            one.client.send(new Message.Refused(requestId, null, "FORBIDDEN"));
        } else if (cursor == null || cursor.isEmpty() || cursor.length() > 256) {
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
            // A later failure of this round is told again.
            one.stale = false;
            for (var entry : position.getValue()) {
                tell(one, entry.getKey(), entry.getValue(), answer.get(), recovered);
            }
        }
        if (Duration.between(one.spoke, now).compareTo(HEARTBEAT) >= 0) {
            one.spoke = now;
            one.client.send(new Message.Heartbeat(now));
        }
    }

    private Optional<Changes> read(UUID session, String cursor) {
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
            return views.changes(session, cursor);
        } finally {
            reads.release();
        }
    }

    private void tell(Connection one, String id, Subscription subscription, Changes changes, boolean recovered) {
        if (changes.resnapshot()) {
            one.subscriptions.remove(id);
            one.client.send(new Message.ResnapshotRequired(id));
            return;
        }
        if (changes.cursor().equals(subscription.cursor()) && !recovered) {
            return;
        }
        // Gone if it was unsubscribed meanwhile.
        if (one.subscriptions.replace(id, subscription, new Subscription(subscription.filter(), changes.cursor()))) {
            // Sent also when nothing matches, so that the cursor moves without a gap.
            one.client.send(new Message.Delta(
                    id,
                    subscription.cursor(),
                    changes.cursor(),
                    changes.asOf(),
                    subscription.filter().select(changes.changes())));
        }
    }

    private void drop(String id, Connection one, Client.Closing why) {
        connections.remove(id);
        one.client.close(why);
    }
}
