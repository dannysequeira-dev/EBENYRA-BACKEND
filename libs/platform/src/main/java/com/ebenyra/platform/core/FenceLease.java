package com.ebenyra.platform.core;

/**
 * A verified state and how long it may be relied on. The time is counted on a monotonic clock from the
 * moment the request was sent, so that a slow answer cannot outlive the quiet period of the control
 * plane.
 *
 * @param expiresNanos on the monotonic clock of this process
 */
public record FenceLease(LeaseStatement statement, long expiresNanos) {

    public boolean validAt(long nanos) {
        return expiresNanos - nanos > 0;
    }

    public long epoch() {
        return statement.epoch();
    }

    /**
     * Whether the signed phase allows a mode. An open epoch needs the intake flag for intake. A
     * legacy state, which only a service that is explicitly configured for it accepts at all, allows
     * regular work as before the first recovery epoch.
     */
    public boolean permits(AdmissionMode mode, boolean needsIntake) {
        String phase = statement.phase();
        return switch (mode) {
            case RECORD, FREEZE, RECONCILE -> true;
            case REGULAR -> phase.equals("LEGACY") || (phase.equals("OPEN") && (!needsIntake || statement.intake()));
            case REASSERT -> phase.equals("REASSERTING");
            case QUARANTINE -> phase.equals("RECONCILING");
        };
    }
}
