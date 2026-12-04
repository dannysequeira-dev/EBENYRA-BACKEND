package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.domain.EvidenceFreeze;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;

/**
 * How an incident stands.
 *
 * @param phase the phase of the control head, or {@code SUPERSEDED} once another incident replaced it
 * @param checkpointSequence null until a restore is declared, 0 when nothing is restored
 * @param evidenceDigest null until the evidence is frozen
 * @param controlHead the log entry named by the frozen evidence, else null
 */
public record IncidentView(
        String incidentId,
        long epoch,
        String phase,
        Long checkpointSequence,
        String checkpointDigest,
        String evidenceDigest,
        String controlHead) {

    static final String SUPERSEDED = "SUPERSEDED";

    static IncidentView of(RecoveryIncident incident, String phase) {
        return new IncidentView(
                incident.id().toString(),
                incident.epoch().value(),
                phase,
                incident.declaration()
                        .map(declared -> declared.checkpoint().value())
                        .orElse(null),
                incident.declaration()
                        .map(declared -> declared.checkpointDigest())
                        .orElse(null),
                incident.freeze().map(EvidenceFreeze::digest).orElse(null),
                incident.freeze().map(EvidenceFreeze::controlHead).orElse(null));
    }

    static IncidentView of(RecoveryIncident incident) {
        return of(incident, incident.phase().name());
    }
}
