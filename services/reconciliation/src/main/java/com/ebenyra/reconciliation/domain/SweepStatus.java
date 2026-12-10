package com.ebenyra.reconciliation.domain;

/** How a scheduled sweep of routine reconciliation ended, or that it is still running. */
public enum SweepStatus {
    RUNNING,
    /** Every scope that the sweep was told about produced a durable run, whatever that run found. */
    COMPLETE,
    /** At least one scope produced no run (an error, a timeout, a fenced gate) or was not reached. */
    PARTIAL,
    /** The instance was asked to stop and finished the scope it was on. */
    INTERRUPTED,
    /** Its lease expired while it was running, so another instance took over. */
    ABANDONED
}
