package com.ebenyra.transactions.application;

import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.Scope;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.application.port.RestoreRecords;
import com.ebenyra.transactions.application.port.SagaSteps;
import com.ebenyra.transactions.domain.Escalation;
import com.ebenyra.transactions.domain.MoneyOperation;
import com.ebenyra.transactions.domain.RecordedStep;
import com.ebenyra.transactions.domain.StepResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends the steps that Transactions recorded once more to an owner that may have lost them in a
 * restore, through the ordinary idempotent commands, in the reassertion phase only. It repeats until a
 * pass applies nothing new.
 *
 * <p>It creates, releases, reverses and compensates nothing on its own. What an owner denies or
 * refuses, and what is older than derived identities, becomes an escalation for a person. Every
 * outcome is kept before it is stated, so an interrupted run resumes with the next pass number.
 * Remote calls never happen inside a transaction.
 */
public class ReassertionService {

    private static final Logger LOG = LoggerFactory.getLogger(ReassertionService.class);

    private static final int MAXIMUM_PASSES = 12;

    private final RestoreRecords records;
    private final MoneyOperations operations;
    private final SagaSteps steps;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate gate;
    private final UnitOfWork transaction;

    public ReassertionService(
            RestoreRecords records,
            MoneyOperations operations,
            SagaSteps steps,
            RecoveryControlEvidence evidence,
            AdmissionGate gate,
            UnitOfWork transaction) {
        this.records = records;
        this.operations = operations;
        this.steps = steps;
        this.evidence = evidence;
        this.gate = gate;
        this.transaction = transaction;
    }

    /**
     * @param passes the passes that this call made
     * @param evidenceKept every statement was kept by the control plane
     * @param settled the last pass applied nothing new
     */
    public record Report(int passes, long applied, int escalations, boolean settled, boolean evidenceKept) {}

    private record Outcome(RecordedStep step, String outcome, String reason) {}

    /**
     * @param scope the one scope to reassert, or null for every scope of the deployment
     */
    public Report reassert(UUID incidentId, Scope scope) {
        long epoch = gate.currentEpoch();
        Set<String> applied = new HashSet<>(records.appliedCommands(incidentId));
        int pass = records.nextPass(incidentId);
        int made = 0;
        long total = 0;
        boolean kept = true;
        boolean settled = false;
        while (made < MAXIMUM_PASSES && !settled) {
            List<Outcome> outcomes = new ArrayList<>();
            long progressed = 0;
            for (RecordedStep step : records.recordedSteps(scope)) {
                Outcome outcome = send(step, applied);
                if (outcome.outcome().equals("APPLIED")) {
                    progressed++;
                }
                outcomes.add(outcome);
            }
            kept &= settle(incidentId, epoch, pass, outcomes, progressed);
            total += progressed;
            made++;
            pass++;
            settled = progressed == 0;
        }
        List<Escalation> standing = records.escalations(incidentId);
        return new Report(made, total, standing.size(), settled, kept);
    }

    private Outcome send(RecordedStep step, Set<String> applied) {
        if (step.legacy()) {
            return new Outcome(step, "ESCALATED", "LEGACY_UNVERIFIABLE");
        }
        MoneyOperation operation = operations.require(step.operationId()).atStep(step.step());
        StepResult result;
        try {
            result = steps.reassert(operation, operation.command());
        } catch (RuntimeException e) {
            LOG.error("Reasserting {} failed", step.command(), e);
            return new Outcome(step, "ESCALATED", "SEND_FAILED");
        }
        return switch (result) {
            case StepResult.Applied ignored ->
                new Outcome(step, applied.add(step.command()) ? "APPLIED" : "ALREADY_APPLIED", null);
            case StepResult.Refused refused -> new Outcome(step, "ESCALATED", refused.reason());
            case StepResult.Blocked blocked -> new Outcome(step, "ESCALATED", blocked.reason());
            case StepResult.Unknown unknown -> new Outcome(step, "ESCALATED", unknown.reason());
        };
    }

    /** Keeps the pass, then states it. A step that was applied before stays applied in the record. */
    private boolean settle(UUID incidentId, long epoch, int pass, List<Outcome> outcomes, long progressed) {
        List<Escalation> raised = new ArrayList<>();
        List<Escalation> standing = transaction.admittedCall(AdmissionMode.REASSERT, () -> {
            for (Outcome outcome : outcomes) {
                records.recordStep(incidentId, epoch, pass, outcome.step(), outcome.outcome());
                if (outcome.outcome().equals("ESCALATED")) {
                    Escalation escalation = Escalation.of(
                            incidentId,
                            epoch,
                            outcome.step().owner(),
                            outcome.step().operationId(),
                            outcome.step().step(),
                            outcome.reason());
                    if (records.raise(escalation)) {
                        raised.add(escalation);
                    }
                }
            }
            List<Escalation> all = records.escalations(incidentId);
            records.recordPass(
                    incidentId,
                    epoch,
                    pass,
                    progressed,
                    all.size(),
                    com.ebenyra.platform.core.Digests.sha256Hex(
                            all.stream().map(Escalation::id).sorted().collect(Collectors.joining("\n"))));
            return all;
        });
        boolean kept = true;
        for (Outcome outcome : outcomes) {
            kept &= submit(
                    incidentId,
                    RecoveryStatements.step(
                            incidentId,
                            epoch,
                            outcome.step().owner(),
                            outcome.step().operationId(),
                            outcome.step().step().name(),
                            outcome.outcome()));
        }
        for (Escalation escalation : standing) {
            kept &= submit(incidentId, RecoveryStatements.escalation(escalation));
        }
        String digest = com.ebenyra.platform.core.Digests.sha256Hex(
                standing.stream().map(Escalation::id).sorted().collect(Collectors.joining("\n")));
        kept &= submit(
                incidentId, RecoveryStatements.pass(incidentId, epoch, pass, progressed, standing.size(), digest));
        return kept;
    }

    private boolean submit(UUID incidentId, byte[] statement) {
        return evidence.submit(incidentId, statement).kept();
    }
}
