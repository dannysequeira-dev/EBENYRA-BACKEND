package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.util.Optional;
import java.util.UUID;

public interface BoardStore {

    /** The board of the event, created when new and locked until the transaction ends. */
    EventBoard lock(Scope scope, UUID eventId);

    Optional<EventBoard> find(Scope scope, UUID eventId);

    void save(Scope scope, UUID eventId, EventBoard board);

    /** Whether a command with this key has committed. A replay is answered without asking any owner. */
    boolean answered(Scope scope, String commandKey);

    /** Appends a change of the board to its history. */
    void record(Scope scope, UUID eventId, EventBoard board, String actor, String reason);
}
