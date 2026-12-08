package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.domain.EvidenceFreeze;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RestoreDeclaration;
import java.util.List;

/**
 * How an incident stands.
 *
 * @param phase the phase of the control head, or {@code SUPERSEDED} once another incident replaced it
 * @param checkpointSequence null until a restore is declared, 0 when nothing is restored
 * @param evidenceDigest null until the evidence is frozen
 *
 * @param controlHead the log entry named by the frozen evidence, else null
 * @param scopeCoverage {@code UNDECLARED} until the restore declares a list of scopes that its runs must cover, and
 *     {@code DECLARED} after. Undeclared means that nothing checks which scopes were run: a scope that nobody ran is
 *     not seen. A declared list is the operator's own and does not show that it names every scope that exists.
 * @param scopes the declared list, empty when none was declared
 */
public record IncidentView(
        String incidentId,
        long epoch,
        String phase,
        Long checkpointSequence,
        String checkpointDigest,
        String evidenceDigest,
        String controlHead,
        String scopeCoverage,
        List<String> scopes) {

    public IncidentView {
        scopes = List.copyOf(scopes);
    }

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
                incident.freeze().map(EvidenceFreeze::controlHead).orElse(null),
                incident.declaration().map(RestoreDeclaration::coverage).orElse(RestoreDeclaration.UNDECLARED),
                incident.declaration().map(RestoreDeclaration::scopes).orElse(List.of()));
    }

    static IncidentView of(RecoveryIncident incident) {
        return of(incident, incident.phase().name());
    }
}
