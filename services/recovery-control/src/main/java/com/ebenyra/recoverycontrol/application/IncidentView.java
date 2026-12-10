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
 * @param scopeCoverage how the scopes that the runs must cover were established: {@code VERIFIED_FROM_MANIFEST} when the
 *     declared checkpoint is an {@code ebenyra-backup/3} set that states them, {@code DECLARED_ONLY} when only the
 *     operator listed some, and {@code UNKNOWN_LEGACY} when nothing states which scopes exist: a scope that nobody ran
 *     is then not seen. Only the first is a statement of what the restored set held (and even it does not cover scopes
 *     created after the checkpoint).
 * @param scopes the list that the operator declared, empty when none was declared
 * @param scopeBasis {@code MANIFEST}, {@code FLOOR} (the newest registered set that states scopes, when the declared
 *     one does not) or {@code NONE}
 * @param expectedScopes the scopes that the manifests state, empty when the basis is {@code NONE}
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
        List<String> scopes,
        String scopeBasis,
        List<String> expectedScopes) {

    public IncidentView {
        scopes = List.copyOf(scopes);
        expectedScopes = List.copyOf(expectedScopes);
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
                incident.declaration()
                        .map(declared -> declared.coverage().name())
                        .orElse(RestoreDeclaration.Coverage.UNKNOWN_LEGACY.name()),
                incident.declaration().map(RestoreDeclaration::scopes).orElse(List.of()),
                incident.declaration()
                        .map(declared -> declared.basis().name())
                        .orElse(RestoreDeclaration.ScopeBasis.NONE.name()),
                incident.declaration().map(RestoreDeclaration::expectedScopes).orElse(List.of()));
    }

    static IncidentView of(RecoveryIncident incident) {
        return of(incident, incident.phase().name());
    }
}
