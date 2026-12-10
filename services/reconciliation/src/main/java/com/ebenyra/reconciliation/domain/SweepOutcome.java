package com.ebenyra.reconciliation.domain;

/** What became of one scope of a sweep, after its attempts. */
public enum SweepOutcome {
    PASSED(true),
    DISCREPANCIES(true),
    INCONCLUSIVE(true),
    /** The run itself ended {@code FAILED}: it is durable and it says why. */
    RUN_FAILED(true),
    /** Every attempt failed before a run ended. */
    ERROR(false),
    /** Every attempt exceeded its time limit. */
    TIMED_OUT(false),
    /** The fence closed while the sweep was running: routine work stops and nothing is forced. */
    FENCED(false);

    private final boolean producedRun;

    SweepOutcome(boolean producedRun) {
        this.producedRun = producedRun;
    }

    /** Whether the scope has a durable run. Coverage is about this, not about what the run found. */
    public boolean producedRun() {
        return producedRun;
    }

    public static SweepOutcome of(RunStatus status) {
        return switch (status) {
            case PASSED -> PASSED;
            case DISCREPANCIES -> DISCREPANCIES;
            case INCONCLUSIVE -> INCONCLUSIVE;
            case FAILED, RUNNING -> RUN_FAILED;
        };
    }
}
