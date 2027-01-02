package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Lock;
import java.util.Optional;
import java.util.UUID;

public interface LockStore {

    /** The newest revision, if the market was ever locked in the profile. */
    Optional<Lock> latest(Scope scope, UUID profileId, UUID marketId);

    void add(Scope scope, Lock lock, Attribution by);
}
