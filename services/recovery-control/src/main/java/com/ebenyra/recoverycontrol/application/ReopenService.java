package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.domain.ApprovalPolicy;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.KeptApproval;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.ReopenAuthorization;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The only way to {@code OPEN}, taken only when an operator asks: nothing reopens by itself. The
 * decision, the consumed approvals, the log entry and the head commit together under the head lock.
 */
public class ReopenService {

    private static final Logger LOG = LoggerFactory.getLogger(ReopenService.class);

    private final RecoveryContext context;
    private final CurrentAuthorities authorities;
    private final RefusalAudit audit;
    private final Approvals approvals;
    private final IncidentEvidence evidence;
    private final Incidents incidents;
    private final ControlHeads heads;
    private final ControlLog log;
    private final UnitOfWork transaction;

    public ReopenService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            RefusalAudit audit,
            Approvals approvals,
            IncidentEvidence evidence,
            Incidents incidents,
            ControlHeads heads,
            ControlLog log,
            UnitOfWork transaction) {
        this.context = context;
        this.authorities = authorities;
        this.audit = audit;
        this.approvals = approvals;
        this.evidence = evidence;
        this.incidents = incidents;
        this.heads = heads;
        this.log = log;
        this.transaction = transaction;
    }

    /** Repeating it after success changes nothing. Intake stays closed until the owners are open. */
    public IncidentView reopen(UUID incidentId, String actor) {
        return audit.audited(
                "REOPEN_REFUSED",
                incidentId.toString(),
                "-",
                actor,
                () -> transaction.call(() -> decide(incidentId, actor)));
    }

    private IncidentView decide(UUID incidentId, String actor) {
        ControlHead head = context.lockedHead();
        RecoveryIncident incident = context.current(head, incidentId);
        if (incident.phase() == RecoveryPhase.OPEN) {
            return IncidentView.of(incident);
        }
        // First of all: no approval stands in for evidence that is missing or no longer complete.
        incident.requireEvidenceStillComplete(evidence.summary(incidentId));
        List<KeptApproval> pending = approvals.pending().stream()
                .filter(waiting -> waiting.approval().statement().incident().equals(incidentId))
                .toList();
        ReopenAuthorization authorization = ApprovalPolicy.authorize(pending, authorities.context(head, incident));
        RecoveryIncident open = incident.reopen(authorization);
        pending.forEach(approval -> approvals.markConsumed(approval.id()));
        long sequence = log.enter(
                "REOPENED",
                LogEntries.of(
                        "reopen",
                        LogEntries.field("incident", incidentId),
                        LogEntries.field("epoch", incident.epoch().value()),
                        LogEntries.field("authorization", authorization.digest())),
                actor);
        // Written first: the database allows it only while the head still awaits authorization.
        incidents.keepReopening(open, sequence);
        heads.move(open.phase(), sequence);
        LOG.warn("Recovery epoch {} reopened", incident.epoch().value());
        return IncidentView.of(open);
    }
}
