package com.ebenyra.common.application.ports;

/**
 * The port that a use case calls first, inside its own transaction, before it changes anything. It
 * refuses with a retryable problem unless the fence admits the mode. Only application code calls it:
 * admission is never decided in the domain.
 */
public interface AdmissionGate {

    /**
     * Refuses unless the verified lease and the database gate both admit the mode.
     *
     * @return the context that admission was granted under, built from the same lease and gate row as the check
     */
    AdmittedContext admit(AdmissionMode mode);

    /** The epoch of the verified lease that admission is judged under. */
    long currentEpoch();

    /**
     * The incident that the verified lease names, as the control plane signed it, or {@code -} when there is
     * none. A command of a recovery that names another incident is not for this epoch.
     */
    String currentIncident();
}
