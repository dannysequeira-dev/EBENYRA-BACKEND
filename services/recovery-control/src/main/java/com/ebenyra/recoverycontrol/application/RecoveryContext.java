package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import java.util.UUID;

/**
 * How every use case reads the head and the current incident: locked, so that decisions about them are
 * taken one at a time, and only on the database of the served environment.
 */
public class RecoveryContext {

    private final ControlHeads heads;
    private final Incidents incidents;
    private final ControlIdentity served;

    public RecoveryContext(ControlHeads heads, Incidents incidents, ControlIdentity served) {
        this.heads = heads;
        this.incidents = incidents;
        this.served = served;
    }

    /** Must run inside a transaction, which holds the lock until it ends. */
    ControlHead lockedHead() {
        return heads.lock()
                .orElseThrow(() -> Problem.conflict("TRUST_REQUIRED", "No trust document is registered"))
                .requireServes(served);
    }

    /** Only the incident that opened the current epoch can still change. */
    RecoveryIncident current(ControlHead head, UUID id) {
        if (!head.incident().map(id::equals).orElse(false)) {
            incidents.find(id, head.phase()).orElseThrow(Problem::notFound);
            throw Problem.conflict("INCIDENT_SUPERSEDED", "Another incident replaced this one");
        }
        return read(id, head.phase());
    }

    RecoveryIncident read(UUID id, RecoveryPhase phase) {
        return incidents.find(id, phase).orElseThrow(Problem::notFound);
    }
}
