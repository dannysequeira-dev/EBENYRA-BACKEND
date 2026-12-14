package com.ebenyra.common.application.ports;

/**
 * What a mutating command asks to be admitted as. The fence decides, from the state that the control
 * plane signed, which of them its phase allows.
 */
public enum AdmissionMode {
    /** New work of the service itself, such as a worker or an owner effect: it needs an open epoch. */
    REGULAR,
    /** New money intents and decisions from clients: it needs an open epoch and an open intake. */
    INTAKE,
    /** An owner effect sent again by Transactions after a restore. */
    REASSERT,
    /**
     * Resolving an unfinished operation that a restore found: reading what the owner holds and recording
     * what Transactions concluded from it (ADR-024). It is admitted in the reassertion phase only, it never
     * reopens ordinary intake and it never sends a new effect to an owner.
     */
    RESOLVE,
    /** Recording the outcome of work that was already sent: a fact, not a new effect. */
    RECORD,
    /** Freezing, which is the safe direction and is never refused for the phase. */
    FREEZE,
    /** Reading and evidence for a reconciliation. */
    RECONCILE,
    /** Quarantining what a recovery found lost or ambiguous. */
    QUARANTINE,
    /**
     * Recording the closure of a quarantine (ADR-021). It is admitted in the reconciliation phase only, by the
     * database as well, and no table that holds money lists it: a lift moves nothing, releases nothing and decides
     * nothing.
     */
    LIFT
}
