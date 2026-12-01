package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.ControlHead;
import java.util.Optional;

/** The single head row. Every change of it names a log entry written in the same transaction. */
public interface ControlHeads {

    /**
     * Serializes writers until the transaction ends, also while no head exists yet, and returns the
     * head if there is one.
     */
    Optional<ControlHead> lock();

    /** Creates the head at epoch 0, before any recovery. */
    void open(ControlHead head, int trustVersion, long logSequence);

    void advanceTrust(int trustVersion, long logSequence);
}
