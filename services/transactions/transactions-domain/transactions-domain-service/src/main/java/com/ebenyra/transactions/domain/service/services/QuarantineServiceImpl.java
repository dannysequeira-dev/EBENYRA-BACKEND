package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.service.dto.command.QuarantineFinding;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineReport;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineService;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.service.saga.BoundRecoveryWrite;
import java.util.List;
import java.util.UUID;

/**
 * Isolates what a recovery found lost or ambiguous. A quarantined operation or reservation can only be
 * completed by the intent that was recorded for it: a second decision about the same stake, or the same
 * key with another payload, is refused. Nothing is recreated, released, reversed or compensated.
 */
public class QuarantineServiceImpl implements QuarantineService {

    private final Quarantines quarantines;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate gate;
    private final UnitOfWork transaction;

    public QuarantineServiceImpl(
            Quarantines quarantines, RecoveryControlEvidence evidence, AdmissionGate gate, UnitOfWork transaction) {
        this.quarantines = quarantines;
        this.evidence = evidence;
        this.gate = gate;
        this.transaction = transaction;
    }

    @Override
    public QuarantineReport quarantine(UUID incidentId, Scope scope, List<QuarantineFinding> entries) {
        RecoveryIncidents.require(gate, incidentId);
        long epoch = gate.currentEpoch();
        String scopeText = scope.tenantId() + "." + scope.bookId();
        int added = 0;
        for (QuarantineFinding entry : entries) {
            Quarantine quarantine = new Quarantine(
                    entry.findingId(),
                    incidentId,
                    epoch,
                    Quarantine.Category.valueOf(entry.category().name()),
                    entry.subject(),
                    entry.expectedOperation(),
                    entry.intentHash());
            require(
                    evidence.submit(incidentId, RecoveryStatements.quarantine(quarantine, scopeText)),
                    "The control plane did not keep the quarantine of " + entry.findingId(),
                    "nothing was applied for it");
            if (BoundRecoveryWrite.admitted(
                    transaction, AdmissionMode.QUARANTINE, incidentId, epoch, () -> quarantines.add(quarantine))) {
                added++;
            }
            require(
                    evidence.submit(incidentId, RecoveryStatements.quarantineApplied(quarantine)),
                    "The control plane did not keep that the quarantine of " + entry.findingId() + " was applied",
                    "state it again by calling again");
        }
        return new QuarantineReport(added, true);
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
