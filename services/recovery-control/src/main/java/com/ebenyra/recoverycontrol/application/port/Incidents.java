package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.ReopeningRecord;
import java.util.Optional;
import java.util.UUID;

/**
 * Incidents and the progress of the current one. The phase is that of the control head, and only the
 * incident that the head names can change. The database enforces both.
 */
public interface Incidents {

    /**
     * Any incident, current or replaced.
     *
     * @param phase the phase to read it in
     */
    Optional<RecoveryIncident> find(UUID id, RecoveryPhase phase);

    void open(RecoveryIncident incident);

    /** Writes the declaration, once, while the head is still fenced. */
    void keepDeclaration(RecoveryIncident incident);

    /** Writes or clears the frozen evidence, before the head moves. */
    void keepFreeze(RecoveryIncident incident);

    /** The control log entry and the time of the reopening, if the incident was reopened. */
    Optional<ReopeningRecord> reopening(UUID id);

    /** Writes the reopening, once, while the head still awaits authorization. */
    void keepReopening(RecoveryIncident incident, long logSequence);
}
