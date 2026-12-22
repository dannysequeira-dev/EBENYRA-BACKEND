package com.ebenyra.transactions.domain.service.saga;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Escalation;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.OperationUnderResolution;
import com.ebenyra.transactions.domain.core.events.OperationEvent;
import com.ebenyra.transactions.domain.core.policies.SagaPlan;
import com.ebenyra.transactions.domain.core.services.UnfinishedClassifier;
import com.ebenyra.transactions.domain.core.valueobjects.ConfirmedStep;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedResolution;
import com.ebenyra.transactions.domain.service.mappers.OperationMessages;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import com.ebenyra.transactions.domain.service.ports.output.OwnerReceipts;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves the operations that were unfinished at the checkpoint, from what their owners hold (ADR-024).
 *
 * <p>At each reassertion pass it takes the inventory of every operation without a final outcome in one snapshot,
 * reads from each owner, outside any transaction, the receipt of the original command key of the steps involved, and
 * writes the conclusion for each operation in one local transaction admitted as {@link AdmissionMode#RESOLVE}, under
 * a compare-and-set on the status, the step and the attempts that it read. It sends no effect to an owner and no
 * decision (hold, binding) in any case. What the owners confirm is recorded as the live saga would have recorded it;
 * the single rejection that it makes is the one that the existing rule already makes (D2); everything else is kept
 * as a fact and escalated for a person.
 */
public class UnfinishedOperationResolver {

    private static final Logger LOG = LoggerFactory.getLogger(UnfinishedOperationResolver.class);

    /** The reason of an escalation of an unfinished operation starts with this, so that it can be told apart. */
    public static final String REASON_PREFIX = "UNFINISHED_";

    private static final String ADVANCED = "ADVANCED";
    private static final String FINISHED = "FINISHED";
    private static final String REJECTED = "REJECTED";
    private static final String ESCALATED = "ESCALATED";
    private static final String RETRY = "RETRY";
    private static final String LEFT_AS_IS = "LEFT_AS_IS";

    /**
     * What a pass concluded.
     *
     * @param inventory the operations without a final outcome that the pass began with
     * @param examined how many of them have a conclusion recorded in this pass
     * @param unfinishedAfter how many operations still have no final outcome
     * @param uncertain how many could not be answered, to be asked again
     * @param changed how many operations the pass moved: advanced, finished or rejected
     * @param escalations what must be escalated for a person
     * @param ended the operations that the pass finished or rejected
     * @param operations what the pass concluded about each operation that it examined, to be stated to the control
     *     plane
     */
    public record Result(
            int inventory,
            int examined,
            long unfinishedAfter,
            int uncertain,
            int changed,
            List<Escalation> escalations,
            List<UUID> ended,
            List<ExaminedOperation> operations) {

        public Result {
            escalations = List.copyOf(escalations);
            ended = List.copyOf(ended);
            operations = List.copyOf(operations);
        }

        /** A result that states no operation. */
        public Result(
                int inventory,
                int examined,
                long unfinishedAfter,
                int uncertain,
                int changed,
                List<Escalation> escalations,
                List<UUID> ended) {
            this(inventory, examined, unfinishedAfter, uncertain, changed, escalations, ended, List.of());
        }

        /** SHA-256 of the sorted lines of the operations that the pass examined; of nothing when there were none. */
        public String inventoryDigest() {
            return Digests.sha256Hex(operations.stream()
                    .map(ExaminedOperation::line)
                    .sorted()
                    .collect(java.util.stream.Collectors.joining("\n")));
        }

        /** Every operation of the inventory was examined and none is left to ask again. */
        public boolean complete() {
            return examined == inventory && uncertain == 0;
        }

        public static Result none() {
            return new Result(0, 0, 0, 0, 0, List.of(), List.of(), List.of());
        }
    }

    /**
     * One examined operation as it is stated to the control plane. The line is what the inventory digest covers.
     *
     * @param scope tenant.book
     * @param receiptsDigest the digest of the owner answers that the conclusion rests on
     */
    public record ExaminedOperation(
            UUID operationId,
            String scope,
            String type,
            Step before,
            Step after,
            UnfinishedClassification classification,
            String receiptsDigest) {

        public String line() {
            return operationId + ":" + before + ":" + classification + ":" + after;
        }
    }

    private enum Written {
        RECORDED,
        LOST,
        COMPETING
    }

    /** Preserves a non-error result while rolling back the whole admitted write. */
    private static final class ResolutionRollback extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final Written result;

        private ResolutionRollback(Written result) {
            super(result.name());
            this.result = result;
        }
    }

    private final MoneyOperations operations;
    private final Reservations reservations;
    private final OperationEvents events;
    private final OwnerReceipts receipts;
    private final RestoreRecords records;
    private final MoneyMetrics metrics;
    private final UnitOfWork transaction;

    public UnfinishedOperationResolver(
            MoneyOperations operations,
            Reservations reservations,
            OperationEvents events,
            OwnerReceipts receipts,
            RestoreRecords records,
            MoneyMetrics metrics,
            UnitOfWork transaction) {
        this.operations = operations;
        this.reservations = reservations;
        this.events = events;
        this.receipts = receipts;
        this.records = records;
        this.metrics = metrics;
        this.transaction = transaction;
    }

    /**
     * @param scope the one scope that the pass covers, or null for every scope of the deployment
     */
    public Result resolve(UUID incidentId, long epoch, int pass, Scope scope) {
        List<OperationUnderResolution> inventory = transaction.snapshot(() -> operations.unfinished(scope));
        int examined = 0;
        int uncertain = 0;
        int changed = 0;
        List<Escalation> escalations = new ArrayList<>();
        List<UUID> ended = new ArrayList<>();
        List<ExaminedOperation> stated = new ArrayList<>();
        for (OperationUnderResolution item : inventory) {
            MoneyOperation operation = item.operation();
            UnfinishedResolution resolution = classify(item);
            Written written = write(incidentId, epoch, pass, item, resolution);
            UnfinishedClassification recorded = resolution.classification();
            Step subject = resolution.subject();
            if (written == Written.COMPETING) {
                // The reservation is not where this operation expects it: another decision holds it. Nothing of the
                // chain was kept, and what was read is recorded as a competing decision.
                recorded = UnfinishedClassification.COMPETING_DECISION;
                subject = resolution.confirmed().isEmpty()
                        ? resolution.before()
                        : resolution.confirmed().getLast().step();
                UnfinishedResolution competing = new UnfinishedResolution(
                        recorded,
                        resolution.before(),
                        List.of(),
                        resolution.before(),
                        subject,
                        recorded.name(),
                        resolution.evidence());
                written = write(incidentId, epoch, pass, item, competing);
                resolution = competing;
            }
            if (written != Written.RECORDED) {
                LOG.warn(
                        "Operation {} changed while it was examined, or could not be recorded; it is examined again",
                        operation.id());
                continue;
            }
            examined++;
            stated.add(new ExaminedOperation(
                    operation.id(),
                    operation.scope().tenantId() + "." + operation.scope().bookId(),
                    operation.type().name(),
                    operation.step(),
                    resolution.after(),
                    recorded,
                    Digests.sha256Hex(resolution.evidence())));
            if (recorded == UnfinishedClassification.UNCERTAIN) {
                uncertain++;
            }
            if (recorded.escalates()) {
                escalations.add(Escalation.of(
                        incidentId, epoch, owner(subject), operation.id(), subject, REASON_PREFIX + recorded.name()));
            }
            if (!resolution.confirmed().isEmpty() || resolution.rejects()) {
                changed++;
            }
            if (resolution.finishes() || resolution.rejects()) {
                ended.add(operation.id());
                metrics.operationFinished(
                        operation.type(), resolution.finishes() ? OperationStatus.SUCCEEDED : OperationStatus.REJECTED);
            }
        }
        long after = transaction.snapshot(() -> operations.countUnfinished(scope));
        return new Result(inventory.size(), examined, after, uncertain, changed, escalations, ended, stated);
    }

    private static String owner(Step step) {
        return step.name().startsWith("LEDGER") ? "ledger" : "wallet";
    }

    /** Reads the owners, outside any transaction. A failure to read is no answer, never a conclusion. */
    private UnfinishedResolution classify(OperationUnderResolution item) {
        return UnfinishedClassifier.classify(item, step -> probe(item.operation(), step));
    }

    private OwnerAnswer probe(MoneyOperation operation, Step step) {
        try {
            return receipts.read(operation, step);
        } catch (RuntimeException e) {
            LOG.error("Reading the receipt of {} at {} failed; it is asked again", operation.id(), step, e);
            return new OwnerAnswer.Unavailable("PROBE_FAILED");
        }
    }

    private static String action(UnfinishedResolution resolution) {
        if (resolution.finishes()) {
            return FINISHED;
        }
        if (resolution.rejects()) {
            return REJECTED;
        }
        if (!resolution.confirmed().isEmpty()) {
            return ADVANCED;
        }
        return switch (resolution.classification().action()) {
            case ESCALATE -> ESCALATED;
            case RETRY -> RETRY;
            case LEAVE -> LEFT_AS_IS;
            case ADVANCE, REJECT -> throw new IllegalStateException("A move has its own action");
        };
    }

    /**
     * Writes the whole conclusion for one operation in one transaction, or nothing. It loses when the operation is
     * no longer as it was read, which is not an error: the operation is examined again in the next pass.
     */
    private Written write(
            UUID incidentId, long epoch, int pass, OperationUnderResolution item, UnfinishedResolution resolution) {
        MoneyOperation operation = item.operation();
        try {
            return BoundRecoveryWrite.admitted(transaction, AdmissionMode.RESOLVE, incidentId, epoch, () -> {
                MoneyOperation cursor = operation;
                for (ConfirmedStep confirmed : resolution.confirmed()) {
                    Step next = SagaPlan.next(operation.type(), confirmed.step(), operation.net());
                    if (!operations.resolveAdvance(cursor, next, confirmed.journalId())) {
                        throw new ResolutionRollback(Written.LOST);
                    }
                    operations.resolveReceipt(operation.id(), confirmed.step(), confirmed.reference());
                    cursor = cursor.resolvedTo(next, confirmed.journalId());
                }
                if (resolution.rejects()) {
                    if (!operations.resolveReject(cursor, resolution.reason())) {
                        throw new ResolutionRollback(Written.LOST);
                    }
                } else if (resolution.confirmed().isEmpty() && !operations.resolveHold(cursor)) {
                    throw new ResolutionRollback(Written.LOST);
                }
                if ((resolution.finishes() || resolution.rejects())
                        && !finish(
                                cursor, resolution.finishes() ? OperationStatus.SUCCEEDED : OperationStatus.REJECTED)) {
                    throw new ResolutionRollback(Written.COMPETING);
                }
                records.recordOperation(
                        incidentId,
                        epoch,
                        pass,
                        operation,
                        resolution.after(),
                        resolution.classification(),
                        action(resolution),
                        Digests.sha256Hex(resolution.evidence()));
                return Written.RECORDED;
            });
        } catch (ResolutionRollback rollback) {
            return rollback.result;
        } catch (RuntimeException e) {
            if (e instanceof Problem problem
                    && ("INCIDENT_MISMATCH".equals(problem.code())
                            || "RECOVERY_EPOCH_MISMATCH".equals(problem.code()))) {
                throw problem;
            }
            LOG.error("Recording the resolution of operation {} failed; it is examined again", operation.id(), e);
            return Written.LOST;
        }
    }

    /** The operation, its reservation and its fact end together, as in the saga. False when the reservation moved. */
    private boolean finish(MoneyOperation operation, OperationStatus outcome) {
        if (operation.reservationId() != null) {
            var transition = operation.settlement(
                    outcome,
                    () -> operations.require(operation.originalOperationId()).type());
            if (!reservations.move(operation.reservationId(), transition)) {
                return false;
            }
        }
        events.publish(
                operation.scope(),
                OperationMessages.of(
                        operation.id(),
                        outcome == OperationStatus.SUCCEEDED
                                ? new OperationEvent.Committed(operation.type(), operation.currency())
                                : new OperationEvent.Rejected(operation.type(), operation.currency())));
        return true;
    }
}
