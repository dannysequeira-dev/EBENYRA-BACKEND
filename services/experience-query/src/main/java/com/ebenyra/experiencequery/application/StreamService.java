package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.application.port.StreamStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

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
            stream.restart();
            scopes.forEach(stream::open);
        });
    }

    /** Records what stopped being shown because its time ran out. */
    public void sweep() {
        Instant now = clock.instant();
        scopes.forEach(scope -> transaction.run(() -> {
            if (store.readable()) {
                stream.lapsed(scope, now);
            }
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
            var changes = new ArrayList<Change>();
            long read = from.sequence();
            for (var entry : stream.after(scope, from.sequence(), MAX_ENTRIES)) {
                read = entry.sequence();
                var shown = store.shown(scope, entry.eventId(), VISIBLE, now);
                if (shown.isPresent() || entry.wasVisible()) {
                    changes.add(new Change(
                            entry.sequence(),
                            entry.eventId(),
                            shown.map(QueryService::event).orElse(null)));
                }
            }
            return new Changes(false, changes, new Position(head.epoch(), read), now);
        });
    }
}
