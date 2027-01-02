package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.util.Optional;
import java.util.UUID;

public interface SuspensionStore {

    Optional<Suspension> find(Scope scope, UUID profileId, UUID marketId);

    /** Answers false, and stores nothing, when the version before the given one is not the one held. */
    boolean advance(Scope scope, Suspension next);

    /** The history of a change, in the transaction that made it. */
    void history(Scope scope, Suspension changed, String actor, String reason, Attribution by);

    /** The reference of the person who made that version, if a person did. */
    Optional<String> changedBy(Scope scope, Suspension suspension);
}
