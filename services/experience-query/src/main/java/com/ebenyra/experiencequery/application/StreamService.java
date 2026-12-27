package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.application.port.StreamStore;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What changed for a book since a position. A change states the event as it is when read, or that it is gone; an event
 * that was never shown is not mentioned, so a position cannot be used to learn of one.
 */
public class StreamService {

    private static final int MAX_ENTRIES = 200;
    private static final List<String> VISIBLE = List.of("SCHEDULED", "IN_PROGRESS");

    private final StreamStore stream;
    private final ProjectionStore store;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final List<Scope> scopes;

    public StreamService(
            StreamStore stream, ProjectionStore store, UnitOfWork transaction, Clock clock, List<Scope> scopes) {
        this.stream = stream;
        this.store = store;
        this.transaction = transaction;
        this.clock = clock;
        this.scopes = List.copyOf(scopes);
    }

    public record Position(UUID epoch, long sequence) {}

    /** @param event the event now, or null when it is no longer shown */
    public record Change(long sequence, UUID eventId, QueryService.Event event) {}

    /**
     * @param resnapshot the position can no longer be continued: read the view again and go on from {@code next}
     * @param next where to go on from
     */
    public record Changes(boolean resnapshot, List<Change> changes, Position next, Instant asOf) {
        public Changes {
            changes = List.copyOf(changes);
        }
    }

    /** At start: positions taken before may belong to a view that was since restored. */
    public void started() {
        transaction.run(() -> {
            stream.restart(clock.instant());
            scopes.forEach(stream::open);
        });
    }

    /** Records what stopped being shown because its time ran out. */
    public void sweep() {
        scopes.forEach(scope -> transaction.run(() -> {
            if (!store.readable()) {
                return;
            }
            Instant since = stream.lock(scope);
            Instant now = clock.instant();
            // Only what could be seen then: a lapse of something never shown is not told.
            store.shown(scope, stream.lapsing(scope, since, now), VISIBLE, since)
                    .forEach(listed -> stream.append(scope, listed.card().eventId(), true));
            stream.swept(scope, now);
        }));
    }

    /** The position of the view now, to be taken in the same snapshot as what it shows. */
    public Position position(Scope scope) {
        return stream.head(scope)
                .map(head -> new Position(head.epoch(), head.lastSequence()))
                .orElseThrow(Problem::notFound);
    }

    public Changes since(Scope scope, Position from) {
        return transaction.snapshot(() -> {
            if (!store.readable()) {
                throw new Problem(ErrorKind.UNAVAILABLE, "PROJECTION_REBUILDING", "The view is being rebuilt", true);
            }
            Instant now = clock.instant();
            var head = stream.head(scope).orElseThrow(Problem::notFound);
            if (!head.epoch().equals(from.epoch())
                    || from.sequence() < head.oldestKept()
                    || from.sequence() > head.lastSequence()) {
                return new Changes(true, List.of(), new Position(head.epoch(), head.lastSequence()), now);
            }
            var entries = stream.after(scope, from.sequence(), MAX_ENTRIES);
            // One change for each event, at its last entry, as it is now.
            Map<UUID, Long> last = new LinkedHashMap<>();
            Set<UUID> heard = new HashSet<>();
            for (var entry : entries) {
                last.remove(entry.eventId());
                last.put(entry.eventId(), entry.sequence());
                if (entry.wasVisible()) {
                    heard.add(entry.eventId());
                }
            }
            Map<UUID, QueryService.Event> shown = store.shown(scope, List.copyOf(last.keySet()), VISIBLE, now).stream()
                    .map(QueryService::event)
                    .collect(Collectors.toMap(QueryService.Event::eventId, event -> event));
            var changes = last.entrySet().stream()
                    .filter(one -> shown.containsKey(one.getKey()) || heard.contains(one.getKey()))
                    .map(one -> new Change(one.getValue(), one.getKey(), shown.get(one.getKey())))
                    .toList();
            long read = entries.isEmpty() ? from.sequence() : entries.getLast().sequence();
            return new Changes(false, changes, new Position(head.epoch(), read), now);
        });
    }
}
