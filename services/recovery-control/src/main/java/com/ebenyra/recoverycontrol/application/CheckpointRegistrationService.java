package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.BackupCheckpoints;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.ManifestReader;
import com.ebenyra.recoverycontrol.domain.BackupCheckpoint;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import com.ebenyra.recoverycontrol.domain.CheckpointRules;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;

/**
 * Registers backup sets in two steps by two actors. The checkpoint sequence advances only in the
 * second one, together with the verified registration. No step here changes the recovery epoch.
 */
public class CheckpointRegistrationService {

    private final ControlHeads heads;
    private final ControlLog log;
    private final BackupCheckpoints checkpoints;
    private final ManifestReader manifests;
    private final UnitOfWork transaction;
    private final ControlIdentity served;

    public CheckpointRegistrationService(
            ControlHeads heads,
            ControlLog log,
            BackupCheckpoints checkpoints,
            ManifestReader manifests,
            UnitOfWork transaction,
            ControlIdentity served) {
        this.heads = heads;
        this.log = log;
        this.checkpoints = checkpoints;
        this.manifests = manifests;
        this.transaction = transaction;
        this.served = served;
    }

    /**
     * Records the set as pending. The same bytes answer with the registration they already have,
     * whatever has happened since, and write nothing.
     */
    public CheckpointRegistration register(byte[] bytes, String registrar) {
        BackupManifest manifest = manifests.read(bytes);
        return transaction.call(() -> {
            ControlHead head = lockedHead();
            return checkpoints
                    .find(manifest.digest())
                    .map(CheckpointRegistration::of)
                    .orElseGet(() -> {
                        requireRegistrable(manifest, head);
                        log.enter("CHECKPOINT_PENDING", bytes, registrar);
                        checkpoints.keepPending(bytes, manifest.digest(), registrar);
                        return new CheckpointRegistration(
                                manifest.digest(), BackupCheckpoint.State.PENDING.name(), null);
                    });
        });
    }

    /** The registered set at a sequence, so that a restore tool can compare its manifest with the registered one. */
    public CheckpointRegistration registeredAt(long sequence) {
        return transaction.call(() -> checkpoints
                .registeredAt(new CheckpointSequence(sequence))
                .map(CheckpointRegistration::of)
                .orElseThrow(Problem::notFound));
    }

    /**
     * Decides a pending registration. A verified set is checked again, because the head may have
     * moved, and gets the next sequence. The log entry, the registration and the head commit
     * together, so a failure at any point consumes no sequence.
     *
     * @param verified false rejects the set for good
     */
    public CheckpointRegistration verify(
            String manifestDigest, String reportDigest, boolean verified, String verifier) {
        return transaction.call(() -> {
            ControlHead head = lockedHead();
            BackupCheckpoint checkpoint = checkpoints.find(manifestDigest).orElseThrow(Problem::notFound);
            checkpoint.requireVerifiableBy(verifier, reportDigest);
            if (checkpoint.state() != BackupCheckpoint.State.PENDING) {
                boolean registered = checkpoint.state() == BackupCheckpoint.State.REGISTERED;
                if (registered != verified) {
                    throw Problem.conflict("CHECKPOINT_DECIDED", "The registration was decided the other way");
                }
                return CheckpointRegistration.of(checkpoint);
            }
            if (!verified) {
                log.enter("CHECKPOINT_REJECTED", entry(manifestDigest, reportDigest), verifier);
                checkpoints.markRejected(manifestDigest, reportDigest, verifier);
                return new CheckpointRegistration(manifestDigest, BackupCheckpoint.State.REJECTED.name(), null);
            }
            requireRegistrable(checkpoint.manifest(), head);
            CheckpointSequence sequence = head.latestCheckpoint().next();
            long logSequence = log.enter("CHECKPOINT_REGISTERED", entry(manifestDigest, reportDigest), verifier);
            checkpoints.markRegistered(manifestDigest, sequence, reportDigest, verifier);
            heads.advanceCheckpoint(sequence, logSequence);
            return new CheckpointRegistration(
                    manifestDigest, BackupCheckpoint.State.REGISTERED.name(), sequence.value());
        });
    }

    private ControlHead lockedHead() {
        return heads.lock()
                .orElseThrow(() -> Problem.conflict("TRUST_REQUIRED", "No trust document is registered"))
                .requireServes(served);
    }

    private void requireRegistrable(BackupManifest manifest, ControlHead head) {
        CheckpointRules.requireRegistrable(manifest, head, checkpoints.newest().map(BackupCheckpoint::manifest));
    }

    private static byte[] entry(String manifestDigest, String reportDigest) {
        return LogEntries.of(
                "checkpoint",
                LogEntries.field("manifest", manifestDigest),
                LogEntries.field("verification-report", reportDigest));
    }
}
