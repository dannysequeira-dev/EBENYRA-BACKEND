package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.domain.ApprovalContext;
import com.ebenyra.recoverycontrol.domain.ApprovalPolicy;
import com.ebenyra.recoverycontrol.domain.ApprovalStatement;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.KeptApproval;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.SignedApproval;
import java.util.UUID;

/**
 * Takes in the approvals of the two authorities. The signature is the authorization; the caller's
 * permission only lets it be submitted. Submitting never reopens.
 */
public class ApprovalService {

    private static final String REFUSED = "APPROVAL_REFUSED";

    private final RecoveryContext context;
    private final CurrentAuthorities authorities;
    private final ApprovalVoiding voiding;
    private final RefusalAudit audit;
    private final Approvals approvals;
    private final ControlLog log;
    private final UnitOfWork transaction;

    public ApprovalService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            ApprovalVoiding voiding,
            RefusalAudit audit,
            Approvals approvals,
            ControlLog log,
            UnitOfWork transaction) {
        this.context = context;
        this.authorities = authorities;
        this.voiding = voiding;
        this.audit = audit;
        this.approvals = approvals;
        this.log = log;
        this.transaction = transaction;
    }

    /** @param signature Base64 over exactly the statement bytes */
    public ApprovalReceipt submit(UUID incidentId, byte[] statement, String signature, String actor) {
        return audit.audited(REFUSED, incidentId.toString(), Digests.sha256Hex(statement), actor, () -> {
            SignedApproval submitted = new SignedApproval(ApprovalStatement.parse(statement), signature);
            return transaction.call(() -> keep(incidentId, submitted, actor));
        });
    }

    private ApprovalReceipt keep(UUID incidentId, SignedApproval submitted, String actor) {
        ControlHead head = context.lockedHead();
        RecoveryIncident incident = context.current(head, incidentId);
        if (incident.freeze().isEmpty()) {
            throw Problem.conflict("EVIDENCE_INCOMPLETE", "There is no frozen evidence to approve");
        }
        if (approvals.nonceUsed(submitted.statement().nonce())) {
            throw Problem.conflict("APPROVAL_REPLAYED", "The nonce of this approval was used before");
        }
        incident.requireAwaitingApproval();
        ApprovalContext current = authorities.context(head, incident);
        ApprovalPolicy.requireValid(submitted, current);
        makeWayFor(submitted, current, actor);
        KeptApproval kept = new KeptApproval(UUID.randomUUID(), submitted);
        long sequence = log.enter(
                "APPROVAL_SUBMITTED", submitted.statement().statement().bytes(), actor);
        approvals.keep(kept, sequence);
        return new ApprovalReceipt(
                kept.id().toString(),
                submitted.statement().role().name(),
                submitted.statement().digest(),
                "PENDING");
    }

    /**
     * One approval per role waits. One that still counts is never displaced; one that no longer does,
     * for instance because it expired, makes way.
     */
    private void makeWayFor(SignedApproval submitted, ApprovalContext current, String actor) {
        voiding.voidPending(
                waiting -> {
                    ApprovalStatement statement = waiting.approval().statement();
                    if (!statement.incident().equals(submitted.statement().incident())
                            || statement.role() != submitted.statement().role()) {
                        return false;
                    }
                    try {
                        ApprovalPolicy.requireValid(waiting.approval(), current);
                    } catch (Problem noLongerValid) {
                        return true;
                    }
                    throw Problem.conflict(
                            "APPROVAL_ALREADY_PENDING", "A valid approval of this authority is already pending");
                },
                "NO_LONGER_VALID",
                actor);
    }
}
