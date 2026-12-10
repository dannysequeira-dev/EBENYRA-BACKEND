package com.ebenyra.recoverycontrol.domain;

/** Why an anchor did not do what was asked. Whatever the kind, the control plane fails closed. */
public final class AnchorFailure extends RuntimeException {

    public enum Kind {
        /** The anchor could not be reached or read: nothing is known. */
        UNAVAILABLE,
        /** The commitment is not the next one of the chain that the anchor holds: another writer, or a fork. */
        CONFLICT,
        /** The chain that the anchor holds does not verify: truncated, reordered, altered or badly signed. */
        CORRUPT
    }

    private final Kind kind;

    public AnchorFailure(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
