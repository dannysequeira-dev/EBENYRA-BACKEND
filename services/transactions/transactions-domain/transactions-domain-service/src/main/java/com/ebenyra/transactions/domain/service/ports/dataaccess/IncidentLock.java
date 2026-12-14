package com.ebenyra.transactions.domain.service.ports.dataaccess;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Serializes the reassertion of one incident, so that two calls cannot number the same pass and the loser
 * lose its records. The lock is held while the work runs, and the work makes remote calls, so it is not a
 * database transaction.
 */
public interface IncidentLock {

    <T> T exclusively(UUID incidentId, Supplier<T> work);
}
