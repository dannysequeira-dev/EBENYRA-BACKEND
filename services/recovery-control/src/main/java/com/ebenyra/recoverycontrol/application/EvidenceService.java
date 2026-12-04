package com.ebenyra.recoverycontrol.application;

import com.ebenyra.platform.core.Actor;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.EvidenceEntry;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.Optional;
import java.util.UUID;

/**
 * Keeps the evidence of the current incident. Each service states only its own kind of evidence, and
 * only an operator reviews an escalation.
 */
public class EvidenceService {

    private final RecoveryContext context;
    private final ControlHeads heads;
    private final ControlLog log;
    private final Incidents incidents;
    private final IncidentEvidence evidence;
    private final ApprovalVoiding voiding;
    private final UnitOfWork transaction;

    public EvidenceService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Incidents incidents,
            IncidentEvidence evidence,
            ApprovalVoiding voiding,
            UnitOfWork transaction) {
        this.context = context;
        this.heads = heads;
        this.log = log;
        this.incidents = incidents;
        this.evidence = evidence;
        this.voiding = voiding;
        this.transaction = transaction;
    }

    /** What was kept, and how the incident stands after it. */
    public record Receipt(String kind, String key, String digest, String phase) {}

    /**
     * Stating the same evidence again changes nothing. New evidence for frozen evidence unfreezes it,
     * so that no approval covers less than there is.
     */
    public Receipt submit(UUID incidentId, byte[] statement, Actor actor) {
        SubmittedEvidence submitted = SubmittedEvidence.parse(statement);
        requireSubmitter(submitted.item(), actor);
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, incidentId);
            EvidenceSet kept = evidence.of(incidentId);
            Optional<EvidenceEntry> earlier = kept.keptAs(submitted.item());
            if (earlier.isPresent()) {
                if (!earlier.get().evidence().digest().equals(submitted.digest())) {
                    throw Problem.conflict("EVIDENCE_CONFLICT", "Other evidence is kept under the same key");
                }
                return receipt(submitted, incident.phase());
            }
            incident.requireAccepts(submitted);
            kept.requireReviewable(submitted.item());
            kept.requireQuarantinable(submitted.item());
            long sequence = log.enter("EVIDENCE_KEPT", statement, actor.name());
            evidence.keep(submitted, sequence);
            if (incident.phase() != RecoveryPhase.AWAITING_AUTHORIZATION) {
                return receipt(submitted, incident.phase());
            }
            return receipt(submitted, unfreeze(incident, sequence, actor.name()).phase());
        });
    }

    private RecoveryIncident unfreeze(RecoveryIncident incident, long sequence, String actor) {
        voiding.voidPending(
                approval -> approval.approval().statement().incident().equals(incident.id()),
                "EVIDENCE_CHANGED",
                actor);
        RecoveryIncident reconciling = incident.unfreeze();
        // Written first: the database clears frozen evidence only while the head still awaits.
        incidents.keepFreeze(reconciling);
        heads.move(reconciling.phase(), sequence);
        return reconciling;
    }

    private static void requireSubmitter(EvidenceItem item, Actor actor) {
        boolean permitted = switch (item.submitter()) {
            case OPERATOR -> actor.has(RecoveryPermissions.OPERATE);
            case RECONCILIATION -> actor.has(RecoveryPermissions.EVIDENCE) && "reconciliation".equals(actor.name());
            case TRANSACTIONS -> actor.has(RecoveryPermissions.EVIDENCE) && "transactions".equals(actor.name());
        };
        if (!permitted) {
            throw Problem.forbidden();
        }
    }

    private static Receipt receipt(SubmittedEvidence submitted, RecoveryPhase phase) {
        return new Receipt(submitted.item().kind().name(), submitted.item().key(), submitted.digest(), phase.name());
    }
}
