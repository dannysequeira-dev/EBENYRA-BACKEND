package com.ebenyra.platform.core;

/**
 * What a mutating command asks to be admitted as. The fence decides, from the state that the control
 * plane signed, which of them its phase allows.
 */
public enum AdmissionMode {
    /** New work of the service: it needs an open epoch, and for intake an open intake. */
    REGULAR,
    /** An owner effect sent again by Transactions after a restore. */
    REASSERT,
    /** Recording the outcome of work that was already sent: a fact, not a new effect. */
    RECORD,
    /** Freezing, which is the safe direction and is never refused for the phase. */
    FREEZE,
    /** Reading and evidence for a reconciliation. */
    RECONCILE,
    /** Quarantining what a recovery found lost or ambiguous. */
    QUARANTINE
}
