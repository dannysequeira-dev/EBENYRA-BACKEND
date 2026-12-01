package com.ebenyra.recoverycontrol.domain;

/**
 * Counts backup sets that were verified and durably registered, and nothing else. It says nothing
 * about recovery: see {@link RecoveryEpoch}.
 */
public record CheckpointSequence(long value) {

    /** No set is registered. No checkpoint carries this number. */
    public static final CheckpointSequence NONE = new CheckpointSequence(0);

    public CheckpointSequence {
        if (value < 0) {
            throw new IllegalArgumentException("A checkpoint sequence is not negative");
        }
    }

    public CheckpointSequence next() {
        return new CheckpointSequence(Math.addExact(value, 1));
    }
}
