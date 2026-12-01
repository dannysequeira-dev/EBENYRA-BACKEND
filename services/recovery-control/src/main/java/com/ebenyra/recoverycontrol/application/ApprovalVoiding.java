package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.domain.KeptApproval;
import java.util.List;
import java.util.function.Predicate;

/** Voids pending approvals, each with its own log entry. It runs in the transaction of its cause. */
public class ApprovalVoiding {

    private final Approvals approvals;
    private final ControlLog log;

    public ApprovalVoiding(Approvals approvals, ControlLog log) {
        this.approvals = approvals;
        this.log = log;
    }

    /** @return the voided approvals */
    List<KeptApproval> voidPending(Predicate<KeptApproval> which, String reason, String actor) {
        List<KeptApproval> voided = approvals.pending().stream().filter(which).toList();
        voided.forEach(approval -> {
            log.enter(
                    "APPROVAL_VOIDED",
                    LogEntries.of(
                            "approval-void",
                            LogEntries.field(
                                    "incident", approval.approval().statement().incident()),
                            LogEntries.field(
                                    "approval", approval.approval().statement().digest()),
                            LogEntries.field("reason", reason)),
                    actor);
            approvals.markVoid(approval.id(), reason);
        });
        return voided;
    }
}
