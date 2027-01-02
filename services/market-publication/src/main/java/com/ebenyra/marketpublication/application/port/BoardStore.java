package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface BoardStore {

    /** The board of the event, created when new and locked until the transaction ends. */
    EventBoard lock(Scope scope, UUID eventId);

    Optional<EventBoard> find(Scope scope, UUID eventId);

    void save(Scope scope, UUID eventId, EventBoard board);

    /** Up to {@code limit} boards of the scope after the given event, in event order. */
    Map<UUID, EventBoard> page(Scope scope, UUID afterEventId, int limit);

    /**
     * Records that the owner stated or answered this revision of the event, 0 for none, and answers the highest one stated. The
     * record is locked until the transaction ends and is taken before any board of the event.
     */
    int ownerStated(UUID tenantId, UUID eventId, int revision);

    /** The books of a tenant that have a board for the event, in a fixed order. */
    List<UUID> books(UUID tenantId, UUID eventId);

    /** Whether contradicting facts of the event were received. Nothing of it is offered until it is rebuilt. */
    boolean quarantined(UUID eventId);

    /** Whether contradicting facts of the market were received. */
    boolean marketQuarantined(UUID marketId);

    /** Whether a command with this key has committed. A replay is answered without asking any owner. */
    boolean answered(Scope scope, String commandKey);

    /**
     * Boards put on whose event can be offered and was last stated in the given span, the oldest statement first.
     */
    List<DueAuthority> due(Instant statedAfter, Instant statedNotAfter, int limit);

    /** Every book that has a board, whatever its state. */
    List<Scope> scopes();

    /** Counts one more renewal of the board and returns the count. */
    long renewal(Scope scope, UUID eventId);

    /** Appends a change of the board to its history, with the person behind it where there is one. */
    void record(Scope scope, UUID eventId, EventBoard board, String actor, String reason, Attribution by);

    /** A change that no person is behind. */
    default void record(Scope scope, UUID eventId, EventBoard board, String actor, String reason) {
        record(scope, eventId, board, actor, reason, null);
    }

    /** Up to {@code limit} events of the book that are put on, after the given one, in event order. */
    List<UUID> onBoard(Scope scope, UUID afterEventId, int limit);
}
