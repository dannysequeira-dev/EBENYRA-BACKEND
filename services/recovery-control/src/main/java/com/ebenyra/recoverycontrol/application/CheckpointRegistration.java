package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.domain.BackupCheckpoint;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;

/**
 * How a registration stands.
 *
 * @param checkpointSequence null until the set is registered
 */
public record CheckpointRegistration(String manifestDigest, String state, Long checkpointSequence) {

    static CheckpointRegistration of(BackupCheckpoint checkpoint) {
        return new CheckpointRegistration(
                checkpoint.digest(),
                checkpoint.state().name(),
                checkpoint.sequence().map(CheckpointSequence::value).orElse(null));
    }
}
