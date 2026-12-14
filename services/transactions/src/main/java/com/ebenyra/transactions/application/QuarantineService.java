package com.ebenyra.transactions.application;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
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
     * a recovery run stated for its finding, in the scope of that run. Only a quarantine that the control plane kept
     * is applied here, so a caller cannot isolate a stake or an operation with values that no run derived. Nothing is
     * applied for a quarantine that was not kept. Once it is applied (or was already), this service states that to the
     * control plane, which does not count a kept quarantine as resolving anything without that statement.
     *
     * <p>An interruption between the steps is repaired only by calling again with the same entries: nothing forces
     * the call and nothing detects that it was not made, except that the incident then never becomes eligible.
     *
     * @param scope the scope of the findings, which the caller's credential must cover
     */
    public Report quarantine(UUID incidentId, Scope scope, List<Entry> entries) {
        RecoveryIncidents.require(gate, incidentId);
        long epoch = gate.currentEpoch();
        String scopeText = scope.tenantId() + "." + scope.bookId();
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
            require(
                    evidence.submit(incidentId, RecoveryStatements.quarantine(quarantine, scopeText)),
                    "The control plane did not keep the quarantine of " + entry.findingId(),
                    "nothing was applied for it");
            if (transaction.admittedCall(AdmissionMode.QUARANTINE, () -> quarantines.add(quarantine))) {
                added++;
            }
            require(
                    evidence.submit(incidentId, RecoveryStatements.quarantineApplied(quarantine)),
                    "The control plane did not keep that the quarantine of " + entry.findingId() + " was applied",
                    "state it again by calling again");
        }
        return new Report(added, true);
    }

    private static void require(RecoveryControlEvidence.Receipt receipt, String what, String consequence) {
        if (receipt.kept()) {
            return;
        }
        String reason = what + " (" + receipt.detail() + "); " + consequence;
        // Only an answer of the control plane is a refusal; an outage or an error of its own is retryable.
        throw receipt.detail().startsWith("REFUSED")
                ? Problem.conflict("QUARANTINE_NOT_KEPT", reason)
                : new Problem(ErrorKind.UNAVAILABLE, "QUARANTINE_NOT_KEPT", reason, true);
    }
}
