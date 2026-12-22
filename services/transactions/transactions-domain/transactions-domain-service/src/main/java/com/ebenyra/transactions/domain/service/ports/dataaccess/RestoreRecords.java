package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Escalation;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.EscalationResolution;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedStep;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The progress of a reassertion, kept so that an interrupted recovery resumes where it stopped. */
public interface RestoreRecords {

    /**
     * Every step with a receipt that an owner holds the effect of, the Ledger first.
     *
     * @param scope the one scope to reassert, or null for every scope of the deployment
     */
    List<RecordedStep> recordedSteps(Scope scope);

    /** The number of the next pass of the incident. */
    int nextPass(UUID incidentId);

    /** The commands that an earlier pass of the incident sent successfully. */
    Set<String> appliedCommands(UUID incidentId);

    void recordStep(UUID incidentId, long epoch, int pass, RecordedStep step, String outcome);

    /** @return whether it is new: an escalation that already stands keeps its first reason */
    boolean raise(Escalation escalation);

    /**
     * Records that a later pass applied the step of an escalation. The escalation is not deleted.
     *
     * @return whether it is new
     */
    boolean resolve(UUID incidentId, long epoch, int pass, String escalationId);

    /** The escalations of the incident that still stand, by identifier: those no pass has superseded. */
    List<Escalation> escalations(UUID incidentId);

    /** Every supersession of the incident, so that a statement that was lost can be stated again. */
    List<EscalationResolution> resolutions(UUID incidentId);

    void recordPass(
            UUID incidentId,
            long epoch,
            int pass,
            String scope,
            long progressed,
            long retrying,
            long escalations,
            String digest);

    /**
     * Keeps what the recovery concluded about one unfinished operation in this pass. It is written in the
     * transaction that changes the operation, or that finds nothing to change.
     *
     * @param action ADVANCED, FINISHED, REJECTED, ESCALATED, RETRY or LEFT_AS_IS
     * @param evidenceDigest the digest of the owner answers that the conclusion rests on
     */
    void recordOperation(
            UUID incidentId,
            long epoch,
            int pass,
            MoneyOperation operation,
            Step after,
            UnfinishedClassification classification,
            String action,
            String evidenceDigest);

    /**
     * Supersedes the escalations of an operation that the recovery raised for it as unfinished and that no pass has
     * superseded, because a pass finished the operation. The escalations are not deleted.
     *
     * @return the escalations that were superseded
     */
    int supersedeUnfinished(UUID incidentId, long epoch, int pass, UUID operationId);
}
