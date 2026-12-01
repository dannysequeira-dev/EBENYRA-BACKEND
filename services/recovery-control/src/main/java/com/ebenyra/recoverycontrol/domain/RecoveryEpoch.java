package com.ebenyra.recoverycontrol.domain;

/**
 * Counts formally initiated incidents, and nothing else. A backup never advances it. It is a type of
 * its own so that it cannot be mistaken for a {@link CheckpointSequence}.
 */
public record RecoveryEpoch(long value) {

    /** Before the first recovery. */
    public static final RecoveryEpoch ZERO = new RecoveryEpoch(0);

    public RecoveryEpoch {
        if (value < 0) {
            throw new IllegalArgumentException("A recovery epoch is not negative");
        }
    }

    public RecoveryEpoch next() {
        return new RecoveryEpoch(Math.addExact(value, 1));
    }
}
