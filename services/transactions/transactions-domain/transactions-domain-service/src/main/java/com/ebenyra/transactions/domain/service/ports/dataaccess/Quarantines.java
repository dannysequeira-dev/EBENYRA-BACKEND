package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.transactions.domain.core.entities.Quarantine;
import java.util.List;
import java.util.UUID;

/** What a recovery isolated. A quarantine is only added, never changed or lifted. */
public interface Quarantines {

    /** The quarantines of an operation identity or of a reservation. */
    List<Quarantine> concerning(UUID operationId, UUID reservationId);

    /** The quarantine of a finding, if there is one. */
    java.util.Optional<Quarantine> find(String findingId);

    /**
     * @return false when the same finding is already quarantined with the same content
     * @throws com.ebenyra.common.domain.exceptions.Problem when it is quarantined with other content
     */
    boolean add(Quarantine quarantine);
}
