package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Optional;
import java.util.UUID;

/**
 * The head of the control plane: the authoritative recovery state of one environment and deployment.
 *
 * @param latestCheckpoint the newest registered backup set; restoring an older one never lowers it
 * @param intake whether new money intents may enter, which is allowed only while open
 * @param incident the incident that opened the current epoch, absent before the first one
 */
public record ControlHead(
        ControlIdentity identity,
        RecoveryEpoch epoch,
        CheckpointSequence latestCheckpoint,
        RecoveryPhase phase,
        boolean intake,
        Optional<UUID> incident,
        int trustVersion) {

    /** A database of another environment or deployment is never written to. */
    public ControlHead requireServes(ControlIdentity expected) {
        if (!identity.equals(expected)) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "CONTROL_PLANE_MISCONFIGURED",
                    "The control database serves another environment or deployment",
                    false);
        }
        return this;
    }
}
