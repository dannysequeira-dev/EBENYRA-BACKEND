package com.ebenyra.transactions.domain.core.services;

import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.OperationUnderResolution;
import com.ebenyra.transactions.domain.core.policies.SagaPlan;
import com.ebenyra.transactions.domain.core.valueobjects.ConfirmedStep;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedResolution;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Classifies an unfinished operation from what its owners hold, following the state table of ADR-024. It is pure:
 * it decides, from the answers that it is given, and it can neither send nor write.
 *
 * <p>It walks the plan of the operation ({@link SagaPlan}) from the step at which the operation stands, reads the
 * owner's receipt for the original command key of each step in turn, goes on past a confirmed step and stops at the
 * first step that is not confirmed. The wallet verification of a deposit is a read with no receipt of its own, so
 * it is confirmed only by a confirmed later step. The absence of a receipt is never read as proof that an effect did
 * not happen, so it is never turned into a rejection.
 */
public final class UnfinishedClassifier {

    /** Where the answers come from. It is asked at most once for a step. */
    @FunctionalInterface
    public interface Evidence {

        OwnerAnswer answer(Step step);
    }

    private static final String HOLD_DECIDED = "HOLD_DECIDED";

    private UnfinishedClassifier() {}

    public static UnfinishedResolution classify(OperationUnderResolution subject, Evidence evidence) {
        MoneyOperation operation = subject.operation();
        // What cannot be read is neither read nor sent: no owner is asked about it.
        if (subject.legacy()) {
            return unread(UnfinishedClassification.LEGACY, operation);
        }
        if (operation.recoveryBlocked()) {
            return unread(UnfinishedClassification.RECOVERY_BLOCKED, operation);
        }
        if (subject.quarantined()) {
            return unread(UnfinishedClassification.QUARANTINED, operation);
        }
        return new Walk(operation, evidence).run();
    }

    private static UnfinishedResolution unread(UnfinishedClassification classification, MoneyOperation operation) {
        return new UnfinishedResolution(
                classification, operation.step(), List.of(), operation.step(), null, classification.name(), "");
    }

    /** One walk along the plan, with the answers that it has read so far. */
    private static final class Walk {

        private final MoneyOperation operation;
        private final Evidence evidence;
        private final Map<Step, OwnerAnswer> read = new LinkedHashMap<>();
        private final List<ConfirmedStep> confirmed = new ArrayList<>();

        Walk(MoneyOperation operation, Evidence evidence) {
            this.operation = operation;
            this.evidence = evidence;
        }

        private OwnerAnswer read(Step step) {
            return read.computeIfAbsent(step, evidence::answer);
        }

        private Step next(Step step) {
            return SagaPlan.next(operation.type(), step, operation.net());
        }

        UnfinishedResolution run() {
            Step current = operation.step();
            while (true) {
                // A verification has no receipt: only the step after it can confirm it.
                Step probed = current == Step.WALLET_VERIFY ? next(current) : current;
                OwnerAnswer answer = read(probed);
                if (!(answer instanceof OwnerAnswer.Confirmed confirmedAnswer)) {
                    return stopped(probed, answer);
                }
                if (current == Step.WALLET_VERIFY) {
                    confirmed.add(
                            new ConfirmedStep(current, operation.walletId().toString(), null));
                    current = probed;
                    continue;
                }
                confirmed.add(new ConfirmedStep(current, confirmedAnswer.reference(), confirmedAnswer.journalId()));
                Step next = next(current);
                if (next == Step.DONE) {
                    return conclude(UnfinishedClassification.CONFIRMED, Step.DONE, null, null);
                }
                current = next;
            }
        }

        private UnfinishedResolution stopped(Step probed, OwnerAnswer answer) {
            return switch (answer) {
                case OwnerAnswer.Unavailable unavailable ->
                    stop(UnfinishedClassification.UNCERTAIN, probed, unavailable.reason());
                case OwnerAnswer.Mismatch ignored -> stop(UnfinishedClassification.IDENTITY_CONFLICT, probed, null);
                case OwnerAnswer.Unrecorded ignored ->
                    stop(UnfinishedClassification.MISSING_RECEIPT_UNCERTAIN, probed, "UNRECORDED");
                case OwnerAnswer.NotFound ignored -> notFound(probed);
                case OwnerAnswer.Denied denied -> denied(probed, denied);
                case OwnerAnswer.Confirmed ignored -> throw new IllegalStateException("A confirmed step goes on");
            };
        }

        /** Whether the restored record shows an attempt at the step where the operation stood. */
        private UnfinishedResolution notFound(Step probed) {
            boolean attempted = confirmed.isEmpty() && operation.attempts() > 0;
            return stop(
                    attempted
                            ? UnfinishedClassification.MISSING_RECEIPT_UNCERTAIN
                            : UnfinishedClassification.UNDISPATCHED,
                    probed,
                    "NOT_FOUND");
        }

        private UnfinishedResolution denied(Step probed, OwnerAnswer.Denied denied) {
            if (probed == Step.WALLET_BIND && HOLD_DECIDED.equals(denied.reason())) {
                return stop(UnfinishedClassification.COMPETING_DECISION, probed, denied.reason());
            }
            if (!narrowRefusal(probed)) {
                return stop(UnfinishedClassification.REFUSAL_AFTER_EFFECT, probed, denied.reason());
            }
            // The one case in which the existing rule rejects (D2): nothing else of the operation may exist.
            Step ledger = ledgerStep();
            if (ledger == null) {
                return stop(UnfinishedClassification.DEFINITIVE_REFUSAL, probed, denied.reason());
            }
            return switch (read(ledger)) {
                case OwnerAnswer.NotFound ignored ->
                    stop(UnfinishedClassification.DEFINITIVE_REFUSAL, probed, denied.reason());
                case OwnerAnswer.Unavailable unavailable ->
                    stop(UnfinishedClassification.UNCERTAIN, ledger, unavailable.reason());
                case OwnerAnswer.Mismatch ignored -> stop(UnfinishedClassification.IDENTITY_CONFLICT, ledger, null);
                case OwnerAnswer.Unrecorded ignored ->
                    stop(UnfinishedClassification.MISSING_RECEIPT_UNCERTAIN, ledger, "UNRECORDED");
                case OwnerAnswer.Confirmed ignored ->
                    stop(UnfinishedClassification.REFUSAL_AFTER_EFFECT, probed, denied.reason());
                case OwnerAnswer.Denied ignored ->
                    stop(UnfinishedClassification.REFUSAL_AFTER_EFFECT, probed, denied.reason());
            };
        }

        /** The first step of the operation, a hold or a binding, that the existing rule may reject. */
        private boolean narrowRefusal(Step probed) {
            return confirmed.isEmpty()
                    && probed == operation.step()
                    && SagaPlan.mayReject(operation.type(), probed, operation.net())
                    && (probed == Step.WALLET_HOLD || probed == Step.WALLET_BIND);
        }

        private Step ledgerStep() {
            return switch (operation.type()) {
                case FINALIZE_WIN, FINALIZE_LOSS, FINALIZE_PAYOUT -> Step.LEDGER_POST;
                case REVERSE -> Step.LEDGER_REVERSE;
                case DEPOSIT, RESERVE, CANCEL -> null;
            };
        }

        private UnfinishedResolution stop(UnfinishedClassification classification, Step at, String reason) {
            Step after = confirmed.isEmpty() ? operation.step() : advanced();
            return conclude(classification, after, at, reason);
        }

        /** The step after the last confirmed one. */
        private Step advanced() {
            return next(confirmed.getLast().step());
        }

        private UnfinishedResolution conclude(
                UnfinishedClassification classification, Step after, Step stop, String reason) {
            StringBuilder basis = new StringBuilder();
            read.forEach((step, answer) ->
                    basis.append(step).append('=').append(answer.fingerprint()).append('\n'));
            return new UnfinishedResolution(
                    classification,
                    operation.step(),
                    confirmed,
                    after,
                    stop,
                    reason == null ? classification.name() : reason,
                    basis.toString());
        }
    }
}
