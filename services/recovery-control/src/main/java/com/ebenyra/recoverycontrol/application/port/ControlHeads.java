package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.RecoveryEpoch;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import java.util.Optional;
import java.util.UUID;

/** The single head row. Every change of it names a log entry written in the same transaction. */
public interface ControlHeads {

    /**
     * Serializes writers until the transaction ends, also while no head exists yet, and returns the
     * head if there is one.
     */
    Optional<ControlHead> lock();

    /** Creates the head at epoch 0, before any recovery. */
    void open(ControlIdentity identity, int trustVersion, long logSequence);

    void advanceTrust(int trustVersion, long logSequence);

    void advanceCheckpoint(CheckpointSequence latest, long logSequence);

    /** Starts the next epoch: fencing, with intake closed, for the given incident. */
    void fence(RecoveryEpoch epoch, UUID incident, long logSequence);

    void move(RecoveryPhase phase, long logSequence);

    void openIntake(long logSequence);
}
