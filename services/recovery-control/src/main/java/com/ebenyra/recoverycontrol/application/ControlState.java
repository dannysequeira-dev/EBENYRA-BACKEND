package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.LogPosition;
import java.util.UUID;

/** The control head as an operator reads it. It is not signed and no service may rely on it. */
public record ControlState(
        String environment,
        String deployment,
        long epoch,
        long latestCheckpointSequence,
        String phase,
        boolean intake,
        String incidentId,
        int trustVersion,
        String controlHead) {

    static ControlState of(ControlHead head, LogPosition log) {
        return new ControlState(
                head.identity().environment(),
                head.identity().deployment(),
                head.epoch().value(),
                head.latestCheckpoint().value(),
                head.phase().name(),
                head.intake(),
                head.incident().map(UUID::toString).orElse(null),
                head.trustVersion(),
                log.text());
    }
}
