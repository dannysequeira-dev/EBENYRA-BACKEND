package com.ebenyra.platform.core;

/**
 * The port that a use case calls first, inside its own transaction, before it changes anything. It
 * refuses with a retryable problem unless the fence admits the mode. Only application code calls it:
 * admission is never decided in the domain.
 */
public interface AdmissionGate {

    /** Refuses unless the verified lease and the database gate both admit the mode. */
    void admit(AdmissionMode mode);

    /** The epoch of the verified lease that admission is judged under. */
    long currentEpoch();
}
