package com.ebenyra.transactions.application;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.application.port.IncidentLock;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.application.port.RestoreRecords;
import com.ebenyra.transactions.application.port.SagaSteps;
import com.ebenyra.transactions.domain.Escalation;
import com.ebenyra.transactions.domain.EscalationResolution;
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
 * pass applies nothing new and has nothing left to retry.
 *
 * <p>It creates, releases, reverses and compensates nothing on its own. An answer that is not known (no
 * response, a server error, a lost lease) is retried, never escalated. A refusal is retried while the pass still
 * made progress, because an effect that one step restored may be the precondition of the next; only a pass that
 * makes no progress turns the refusals that remain into escalations for a person, and what is older than
 * derived identities is always escalated. An escalation that a later pass made unnecessary is superseded by an
 * appended resolution. Every outcome is kept before it is stated, so an interrupted run resumes with the next
 * pass number. Remote calls never happen inside a transaction. Calls for one incident run one at a time.
 *
 * <p>Each pass also resolves the operations that were unfinished at the checkpoint ({@link UnfinishedOperationResolver},
 * ADR-024): it reads what the owners hold for them and records the conclusion, and sends nothing. A pass is settled only
 * when every operation that it began with was examined and none is left to ask again.
 */
public class ReassertionService {

    private static final Logger LOG = LoggerFactory.getLogger(ReassertionService.class);

    private static final int MAXIMUM_PASSES = 12;

    private static final String APPLIED = "APPLIED";
    private static final String ALREADY_APPLIED = "ALREADY_APPLIED";
    private static final String RETRY = "RETRY";
    private static final String ESCALATED = "ESCALATED";
    private static final String REFUSED = "REFUSED";

    private final RestoreRecords records;
    private final MoneyOperations operations;
    private final SagaSteps steps;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate gate;
    private final UnitOfWork transaction;
    private final IncidentLock lock;
    private final UnfinishedOperationResolver resolver;

    public ReassertionService(
            RestoreRecords records,
            MoneyOperations operations,
            SagaSteps steps,
            RecoveryControlEvidence evidence,
            AdmissionGate gate,
            UnitOfWork transaction,
            IncidentLock lock,
            UnfinishedOperationResolver resolver) {
        this.records = records;
        this.operations = operations;
        this.steps = steps;
        this.evidence = evidence;
        this.gate = gate;
        this.transaction = transaction;
        this.lock = lock;
        this.resolver = resolver;
    }

    /**
     * @param passes the passes that this call made
     * @param retrying the steps of the last pass that are still to be retried
     * @param evidenceKept every statement was kept by the control plane
     * @param settled the last pass applied nothing new, moved no operation, has nothing to retry, and examined every
     *     operation that it began with
     * @param inventoryCount the operations without a final outcome at the start of the last pass
     * @param examined how many of them the last pass examined
     * @param unfinishedAfter how many operations still have no final outcome after the last pass
     */
    public record Report(
            int passes,
            long applied,
            long retrying,
            int escalations,
            boolean settled,
            boolean evidenceKept,
            int inventoryCount,
            int examined,
            long unfinishedAfter) {}

    private record Outcome(RecordedStep step, String outcome, String reason) {}

    /**
     * @param scope the one scope to reassert, or null for every scope of the deployment
     */
    public Report reassert(UUID incidentId, Scope scope) {
        RecoveryIncidents.require(gate, incidentId);
        return lock.exclusively(incidentId, () -> run(incidentId, scope));
    }

    private Report run(UUID incidentId, Scope scope) {
        long epoch = gate.currentEpoch();
        String covered = scope == null ? "ALL" : scope.tenantId() + "." + scope.bookId();
        Set<String> applied = new HashSet<>(records.appliedCommands(incidentId));
        int pass = records.nextPass(incidentId);
        int made = 0;
        long total = 0;
        long retrying = 0;
        boolean kept = true;
        boolean settled = false;
        UnfinishedOperationResolver.Result resolution = UnfinishedOperationResolver.Result.none();
        while (made < MAXIMUM_PASSES && !settled) {
            List<Outcome> sent = new ArrayList<>();
            long progressed = 0;
            for (RecordedStep step : records.recordedSteps(scope)) {
                Outcome outcome = send(step, applied);
                if (outcome.outcome().equals(APPLIED)) {
                    progressed++;
                }
                sent.add(outcome);
            }
            // The recorded steps were sent first, so that the owners hold what Transactions recorded; then every
            // unfinished operation is read against them. Nothing is sent for an unfinished operation.
            resolution = resolver.resolve(incidentId, epoch, pass, scope);
            List<Outcome> outcomes = conclude(sent, progressed);
            retrying = outcomes.stream()
                    .filter(outcome -> outcome.outcome().equals(RETRY))
                    .count();
            kept &= settle(incidentId, epoch, pass, covered, outcomes, progressed, retrying, resolution);
            total += progressed;
            made++;
            pass++;
            settled = progressed == 0 && retrying == 0 && resolution.changed() == 0 && resolution.complete();
        }
        return new Report(
                made,
                total,
                retrying,
                records.escalations(incidentId).size(),
                settled,
                kept,
                resolution.inventory(),
                resolution.examined(),
                resolution.unfinishedAfter());
    }

    /**
     * A refusal is final only when the pass made no progress: an effect that another step restored in the same
     * pass may be what the refused one was waiting for.
     */
    private static List<Outcome> conclude(List<Outcome> sent, long progressed) {
        return sent.stream()
                .map(outcome -> outcome.outcome().equals(REFUSED)
                        ? new Outcome(outcome.step(), progressed > 0 ? RETRY : ESCALATED, outcome.reason())
                        : outcome)
                .toList();
    }

    private Outcome send(RecordedStep step, Set<String> applied) {
        if (step.legacy()) {
            return new Outcome(step, ESCALATED, "LEGACY_UNVERIFIABLE");
        }
        StepResult result;
        try {
            MoneyOperation operation = operations.require(step.operationId()).atStep(step.step());
            result = steps.reassert(operation, operation.command());
        } catch (RuntimeException e) {
            LOG.error("Reasserting {} failed; it is retried", step.command(), e);
            return new Outcome(step, RETRY, "SEND_FAILED");
        }
        return switch (result) {
            case StepResult.Applied ignored ->
                new Outcome(step, applied.add(step.command()) ? APPLIED : ALREADY_APPLIED, null);
            case StepResult.Refused refused -> new Outcome(step, REFUSED, refused.reason());
            case StepResult.Blocked blocked -> new Outcome(step, REFUSED, blocked.reason());
            case StepResult.Unknown unknown -> new Outcome(step, RETRY, unknown.reason());
        };
    }

    /** Keeps the pass, then states it. A step that was applied before stays applied in the record. */
    private boolean settle(
            UUID incidentId,
            long epoch,
            int pass,
            String covered,
            List<Outcome> outcomes,
            long progressed,
            long retrying,
            UnfinishedOperationResolver.Result unfinished) {
        // An operation that must be read again counts as a step to retry, so that a pass that retries nothing is one
        // that
        // examined every operation that it began with and heard from every owner it asked.
        long statedRetrying = retrying + (unfinished.inventory() - unfinished.examined()) + unfinished.uncertain();
        List<Escalation> standing = transaction.admittedCall(AdmissionMode.REASSERT, () -> {
            for (Outcome outcome : outcomes) {
                records.recordStep(incidentId, epoch, pass, outcome.step(), outcome.outcome());
                Escalation escalation = Escalation.of(
                        incidentId,
                        epoch,
                        outcome.step().owner(),
                        outcome.step().operationId(),
                        outcome.step().step(),
                        outcome.reason());
                if (outcome.outcome().equals(ESCALATED)) {
                    records.raise(escalation);
                } else if (outcome.outcome().equals(APPLIED)
                        || outcome.outcome().equals(ALREADY_APPLIED)) {
                    // The escalation of this very step, if one stands, is no longer needed.
                    records.resolve(incidentId, epoch, pass, escalation.id());
                }
            }
            // What the resolution of unfinished operations concluded needs a person, or ended an operation.
            for (Escalation escalation : unfinished.escalations()) {
                records.raise(escalation);
            }
            for (UUID ended : unfinished.ended()) {
                records.supersedeUnfinished(incidentId, epoch, pass, ended);
            }
            List<Escalation> all = records.escalations(incidentId);
            records.recordPass(incidentId, epoch, pass, covered, progressed, statedRetrying, all.size(), digestOf(all));
            return all;
        });
        boolean kept = true;
        // What the pass concluded about each unfinished operation, before the escalations and the pass that cite them.
        for (UnfinishedOperationResolver.ExaminedOperation examined : unfinished.operations()) {
            kept &= submit(incidentId, RecoveryStatements.operation(incidentId, epoch, pass, examined));
        }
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
        for (EscalationResolution resolution : records.resolutions(incidentId)) {
            kept &= submit(
                    incidentId,
                    RecoveryStatements.resolution(incidentId, epoch, resolution.escalationId(), resolution.pass()));
        }
        kept &= submit(
                incidentId,
                RecoveryStatements.pass(
                        incidentId,
                        epoch,
                        pass,
                        covered,
                        progressed,
                        statedRetrying,
                        standing.size(),
                        digestOf(standing),
                        unfinished.inventory(),
                        unfinished.inventoryDigest(),
                        unfinished.unfinishedAfter(),
                        unfinished.examined()));
        return kept;
    }

    private static String digestOf(List<Escalation> escalations) {
        return Digests.sha256Hex(
                escalations.stream().map(Escalation::id).sorted().collect(Collectors.joining("\n")));
    }

    private boolean submit(UUID incidentId, byte[] statement) {
        return evidence.submit(incidentId, statement).kept();
    }
}
