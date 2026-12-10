package com.ebenyra.recoverycontrol.application.port;

/** What operations staff watch about the anchor. */
public interface AnchorMetrics {

    /** The state after a verification: {@code VERIFIED}, {@code UNVERIFIED}, {@code ROLLBACK_DETECTED} or {@code FORK_DETECTED}. */
    void verified(String state);

    void appended(long anchorSequence);

    void failed(String kind);
}
