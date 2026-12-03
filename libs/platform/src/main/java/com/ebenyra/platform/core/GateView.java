package com.ebenyra.platform.core;

/** What a service reads from its own gate before it asks for a lease. */
public interface GateView {

    /**
     * @param epoch the epoch recorded in the database of the service
     * @param phase {@code OPEN}, {@code FENCED} or {@code REASSERTING}
     * @param watermark the counter that a restore sets back
     */
    record State(long epoch, String phase, long watermark) {}

    /** Reads the committed gate, outside any transaction. */
    State read();
}
