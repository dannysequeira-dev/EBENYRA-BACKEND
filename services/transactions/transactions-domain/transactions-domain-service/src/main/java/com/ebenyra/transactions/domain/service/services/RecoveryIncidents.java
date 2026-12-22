package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;

/** A command of a recovery names the incident of the epoch that this service holds a lease for. */
final class RecoveryIncidents {

    private RecoveryIncidents() {}

    /**
     * Refuses an incident that is not the one the verified lease names, before anything is written. A caller
     * cannot record a reassertion or a quarantine under an incident that the control plane never started.
     */
    static void require(AdmissionGate gate, UUID incidentId) {
        if (!incidentId.toString().equals(gate.currentIncident())) {
            throw Problem.conflict("INCIDENT_MISMATCH", "The incident is not the one of the current recovery epoch");
        }
    }

    /** The same refusal against the context that admission returned, which is what the write is then made under. */
    static void require(AdmittedContext context, UUID incidentId) {
        if (!incidentId.toString().equals(context.incident())) {
            throw Problem.conflict("INCIDENT_MISMATCH", "The incident is not the one of the current recovery epoch");
        }
    }
}
