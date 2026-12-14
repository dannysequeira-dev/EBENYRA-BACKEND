package com.ebenyra.infrastructure.recoveryadmission;

/** What a service reads from its own gate before it asks for a lease. */
public interface GateView {

    /**
     * @param epoch the epoch recorded in the database of the service
     * @param phase {@code OPEN}, {@code FENCED} or {@code REASSERTING}
     * @param watermark the counter that a restore sets back
     * @param highestEventEpoch the highest epoch in the event table of the gate, which a gate row that
     *     was set back cannot hide
     */
    record State(long epoch, String phase, long watermark, long highestEventEpoch) {

        public State(long epoch, String phase, long watermark) {
            this(epoch, phase, watermark, epoch);
        }
    }

    /** Reads the committed gate, outside any transaction. */
    State read();
}
