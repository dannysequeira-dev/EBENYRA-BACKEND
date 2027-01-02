package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FamilyStore {

    /** The newest version of the family in the profile. */
    Optional<FamilyConfig> latest(
            Scope scope, UUID profileId, UUID eventId, UUID templateId, String periodCode, String conditions);

    /** A profile and event that has a configured family. */
    record Target(Scope scope, UUID profileId, UUID eventId) {}

    /** The targets in a stable order, a bounded number from the offset. */
    List<Target> targets(int offset, int limit);

    /** False when the version exists already. */
    boolean add(Scope scope, FamilyConfig config, Attribution by);

    /** The newest version of every family of the book. */
    List<FamilyConfig> standing(Scope scope);
}
