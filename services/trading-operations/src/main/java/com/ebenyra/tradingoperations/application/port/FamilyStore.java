package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import java.util.Optional;
import java.util.UUID;

public interface FamilyStore {

    /** The newest version of the family in the profile. */
    Optional<FamilyConfig> latest(
            Scope scope, UUID profileId, UUID eventId, UUID templateId, String periodCode, String conditions);

    /** False when the version exists already. */
    boolean add(Scope scope, FamilyConfig config);
}
