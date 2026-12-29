package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.util.Optional;
import java.util.UUID;

public interface SuspensionStore {

    Optional<Suspension> find(Scope scope, UUID profileId, UUID marketId);

    /** Answers false, and stores nothing, when the version before the given one is not the one held. */
    boolean advance(Scope scope, Suspension next);
}
