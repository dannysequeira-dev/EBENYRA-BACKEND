package com.ebenyra.transactions.domain.core.valueobjects;

/**
 * What the recovery concluded about one unfinished operation from what its owners hold (ADR-024). Only
 * {@link #CONFIRMED} lets the operation go on, and {@link #DEFINITIVE_REFUSAL} ends it under the rule that already
 * existed. Everything else is escalated, retried or left as it is, and nothing is ever sent to an owner.
 */
public enum UnfinishedClassification {
    /** The owner holds the effect for this very operation and intent: Transactions lost only its record of it. */
    CONFIRMED(Action.ADVANCE),
    /** A stored refusal of the first step, with no other owner effect: the existing rule rejects it (D2). */
    DEFINITIVE_REFUSAL(Action.REJECT),
    /** A refusal at a step that is not the first, or after another effect of the operation. */
    REFUSAL_AFTER_EFFECT(Action.ESCALATE),
    /** The owner holds the key for another operation or another intent. */
    IDENTITY_CONFLICT(Action.ESCALATE),
    /** No answer: it is asked again in the next pass. */
    UNCERTAIN(Action.RETRY),
    /** The owner holds no receipt and the restored record shows no attempt. Never sent (D1). */
    UNDISPATCHED(Action.ESCALATE),
    /** The owner holds no receipt, or one without an identity. Absence is not proof that nothing happened. */
    MISSING_RECEIPT_UNCERTAIN(Action.ESCALATE),
    /** Another decision, or another operation, already holds what this one would decide. */
    COMPETING_DECISION(Action.ESCALATE),
    /** The operation has no derived identity, so its keys cannot be derived. */
    LEGACY(Action.ESCALATE),
    /** The operation is quarantined: only its original intent may complete it. */
    QUARANTINED(Action.LEAVE),
    /** The operation was blocked before the incident; only the governed resume unblocks it (D4). */
    RECOVERY_BLOCKED(Action.LEAVE);

    /** What the resolution does with the operation. */
    public enum Action {
        ADVANCE,
        REJECT,
        ESCALATE,
        RETRY,
        LEAVE
    }

    private final Action action;

    UnfinishedClassification(Action action) {
        this.action = action;
    }

    public Action action() {
        return action;
    }

    public boolean escalates() {
        return action == Action.ESCALATE;
    }
}
