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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps connected clients informed of their book. It holds nothing durable: a client that reconnects reads its view and
 * subscribes from the cursor of that read. Tenant and book are those of the session and no other.
 */
public final class LiveService {

    private static final int MAX_SUBSCRIPTIONS = 8;
    private static final int MESSAGES_PER_SECOND = 10;
    private static final Duration HEARTBEAT = Duration.ofSeconds(15);

    private final LiveViews views;
    private final Clock clock;
    private final Executor polling;
    private final int maxConnections;
    private final int maxPerBook;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();

    private record Subscription(Filter filter, String cursor) {}

    private static final class Connection {
        private final LiveSession session;
        private final Client client;
        private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
        private final AtomicBoolean polling = new AtomicBoolean();
        private boolean stale;
        private Instant spoke;
        private long second;
        private int received;
        private int opened;

        private Connection(LiveSession session, Client client, Instant now) {
            this.session = session;
            this.client = client;
            this.spoke = now;
        }
    }

    public LiveService(LiveViews views, Clock clock, Executor polling, int maxConnections, int maxPerBook) {
        this.views = views;
        this.clock = clock;
        this.polling = polling;
        this.maxConnections = maxConnections;
        this.maxPerBook = maxPerBook;
    }

    /** The handshake: the ticket is used up only when there is room. */
    public LiveSession admit(String ticket) {
        if (connections.size() >= maxConnections) {
            throw new Problem(ErrorKind.UNAVAILABLE, "BUSY", "No capacity; try again shortly", true);
        }
        return views.redeem(ticket).orElseThrow(Problem::notFound);
    }

    public void connected(String connection, LiveSession session, Client client) {
        long ofBook = connections.values().stream()
                .filter(other -> other.session.bookId().equals(session.bookId())
                        && other.session.tenantId().equals(session.tenantId()))
                .count();
        if (connections.size() >= maxConnections || ofBook >= maxPerBook) {
            client.close(Client.Closing.TOO_MANY);
            return;
        }
        connections.put(connection, new Connection(session, client, clock.instant()));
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
            one.client.send(new Message.Refused(requestId, "FORBIDDEN"));
        } else if (cursor == null || cursor.isEmpty() || cursor.length() > 256) {
            one.client.send(new Message.Refused(requestId, "INVALID_CURSOR"));
        } else if (one.subscriptions.size() >= MAX_SUBSCRIPTIONS) {
            one.client.send(new Message.Refused(requestId, "TOO_MANY_SUBSCRIPTIONS"));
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
            one.client.send(new Message.Refused(requestId, "NOT_FOUND"));
        }
    }

    public void refused(String connection, String requestId, String code) {
        Connection one = connections.get(connection);
        if (one != null) {
            one.client.send(new Message.Refused(requestId, code));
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
        // Subscriptions that stand at the same position share one read.
        Map<String, Optional<Changes>> read = new HashMap<>();
        boolean recovered = one.stale;
        for (var entry : List.copyOf(one.subscriptions.entrySet())) {
            Subscription subscription = entry.getValue();
            Optional<Changes> answer;
            try {
                answer = read.computeIfAbsent(subscription.cursor(), cursor -> views.changes(one.session.id(), cursor));
            } catch (Problem problem) {
                if (problem.kind() == ErrorKind.INVALID) {
                    one.subscriptions.remove(entry.getKey());
                    one.client.send(new Message.Refused(entry.getKey(), problem.code()));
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
            tell(one, entry.getKey(), subscription, answer.get(), recovered);
        }
        one.stale = false;
        if (Duration.between(one.spoke, now).compareTo(HEARTBEAT) >= 0) {
            one.spoke = now;
            one.client.send(new Message.Heartbeat(now));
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
