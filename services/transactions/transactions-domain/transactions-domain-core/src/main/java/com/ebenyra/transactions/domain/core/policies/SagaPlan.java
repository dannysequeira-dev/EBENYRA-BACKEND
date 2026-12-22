package com.ebenyra.transactions.domain.core.policies;

import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Step;

/**
 * The ordering rules of every money saga (ADR-002). {@code net} is only meaningful for reversals:
 * the original credit minus the original capture, so a positive value must be taken back.
 */
public final class SagaPlan {

    private SagaPlan() {}

    public static Step first(OperationType type, long net) {
        return switch (type) {
            case DEPOSIT -> Step.WALLET_VERIFY;
            case RESERVE -> Step.WALLET_HOLD;
            // The Wallet takes the decision of the hold before anything is journaled (ADR-019).
            // So does a cancellation, so that a decision which loses is refused while it has done nothing.
            case FINALIZE_WIN, FINALIZE_LOSS, FINALIZE_PAYOUT, CANCEL -> Step.WALLET_BIND;
            // Funds to be taken back are secured before anything is journaled.
            case REVERSE -> net > 0 ? Step.WALLET_HOLD : Step.LEDGER_REVERSE;
        };
    }

    public static Step next(OperationType type, Step current, long net) {
        return switch (current) {
            case WALLET_VERIFY -> Step.LEDGER_POST;
            case WALLET_HOLD -> type == OperationType.REVERSE ? Step.LEDGER_REVERSE : Step.DONE;
            case WALLET_BIND -> type == OperationType.CANCEL ? Step.WALLET_RELEASE : Step.LEDGER_POST;
            case LEDGER_POST -> type == OperationType.DEPOSIT ? Step.WALLET_CREDIT : Step.WALLET_CAPTURE;
            case LEDGER_REVERSE -> afterReversal(net);
            case WALLET_CAPTURE, WALLET_CREDIT, WALLET_RELEASE -> Step.DONE;
            case DONE -> throw new IllegalStateException("A finished saga has no next step");
        };
    }

    private static Step afterReversal(long net) {
        if (net > 0) {
            return Step.WALLET_CAPTURE;
        }
        return net < 0 ? Step.WALLET_CREDIT : Step.DONE;
    }

    /**
     * Only a refusal of a first step that is a pure check or hold proves that nothing durable
     * happened, so only then may an operation be reported as rejected.
     */
    public static boolean mayReject(OperationType type, Step step, long net) {
        return step == first(type, net)
                && (step == Step.WALLET_HOLD || step == Step.WALLET_VERIFY || step == Step.WALLET_BIND);
    }
}
