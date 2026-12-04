package com.ebenyra.transactions.application;

import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.transactions.application.port.Quarantines;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.Quarantine;
import java.util.List;
import java.util.UUID;

/**
 * Isolates what a recovery found lost or ambiguous. A quarantined operation or reservation can only be
 * completed by the intent that was recorded for it: a second decision about the same stake, or the same
 * key with another payload, is refused. Nothing is recreated, released, reversed or compensated.
 */
public class QuarantineService {

    private final Quarantines quarantines;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate gate;
    private final UnitOfWork transaction;

    public QuarantineService(
            Quarantines quarantines, RecoveryControlEvidence evidence, AdmissionGate gate, UnitOfWork transaction) {
        this.quarantines = quarantines;
        this.evidence = evidence;
        this.gate = gate;
        this.transaction = transaction;
    }

    /** One finding of a reconciliation run, with the one intent that may complete its subject. */
    public record Entry(
            String findingId, Quarantine.Category category, UUID subject, UUID expectedOperation, String intentHash) {}

    /**
     * @param evidenceKept every statement was kept by the control plane
     */
    public record Report(int quarantined, boolean evidenceKept) {}

    /**
     * Each quarantine is first stated to the control plane, which keeps it only if it equals the proposal that
     * a recovery run stated for its finding. Only a quarantine that the control plane kept is applied here, so
     * a caller cannot isolate a stake or an operation with values that no run derived. Nothing is applied for a
     * quarantine that was not kept, and an interruption between the two steps is repaired by calling again.
     */
    public Report quarantine(UUID incidentId, List<Entry> entries) {
        RecoveryIncidents.require(gate, incidentId);
        long epoch = gate.currentEpoch();
        int added = 0;
        for (Entry entry : entries) {
            Quarantine quarantine = new Quarantine(
                    entry.findingId(),
                    incidentId,
                    epoch,
                    entry.category(),
                    entry.subject(),
                    entry.expectedOperation(),
                    entry.intentHash());
            RecoveryControlEvidence.Receipt receipt =
                    evidence.submit(incidentId, RecoveryStatements.quarantine(quarantine));
            if (!receipt.kept()) {
                String reason = "The control plane did not keep the quarantine of " + entry.findingId() + " ("
                        + receipt.detail() + "); nothing was applied for it";
                throw receipt.detail().startsWith("REFUSED")
                        ? Problem.conflict("QUARANTINE_NOT_KEPT", reason)
                        : new Problem(ErrorKind.UNAVAILABLE, "QUARANTINE_NOT_KEPT", reason, true);
            }
            if (transaction.admittedCall(AdmissionMode.QUARANTINE, () -> quarantines.add(quarantine))) {
                added++;
            }
        }
        return new Report(added, true);
    }
}
