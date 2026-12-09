package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.BackupCheckpoint;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import java.util.Optional;

/** Registrations of backup sets, by manifest digest. A decided registration never changes. */
public interface BackupCheckpoints {

    Optional<BackupCheckpoint> find(String manifestDigest);

    /** The registered set with the highest sequence. */
    Optional<BackupCheckpoint> newest();

    Optional<BackupCheckpoint> registeredAt(CheckpointSequence sequence);

    /**
     * The registered set with the highest sequence whose manifest is of the third format, so that it states scopes.
     * A set of the second format is passed over, never read as one that states none.
     */
    Optional<BackupCheckpoint> newestStatingScopes();

    void keepPending(byte[] manifest, String manifestDigest, String registrar);

    void markRegistered(String manifestDigest, CheckpointSequence sequence, String reportDigest, String verifier);

    void markRejected(String manifestDigest, String reportDigest, String verifier);
}
