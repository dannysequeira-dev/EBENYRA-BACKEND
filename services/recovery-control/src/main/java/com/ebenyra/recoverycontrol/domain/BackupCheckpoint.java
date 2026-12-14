package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Optional;

/**
 * One registration of a backup set. It is pending until another actor attests its verification. Only
 * then does it get a {@link CheckpointSequence}.
 *
 * @param manifest the evidence it was registered with
 * @param sequence present exactly when registered
 */
public record BackupCheckpoint(
        BackupManifest manifest, State state, Optional<CheckpointSequence> sequence, String registeredBy) {

    public enum State {
        PENDING,
        REGISTERED,
        REJECTED
    }

    public BackupCheckpoint {
        if ((state == State.REGISTERED) != sequence.isPresent()) {
            throw new IllegalArgumentException("Only a registered checkpoint has a sequence");
        }
    }

    public String digest() {
        return manifest.digest();
    }

    /**
     * The one who registered a set never attests its verification, and the attestation names the
     * report that the manifest names.
     */
    public void requireVerifiableBy(String verifier, String reportDigest) {
        if (registeredBy.equals(verifier)) {
            throw new Problem(
                    ErrorKind.FORBIDDEN, "SEPARATION_REQUIRED", "The registrar of a set cannot verify it", false);
        }
        if (!manifest.verificationReportDigest().equals(reportDigest)) {
            throw Problem.conflict(
                    "VERIFICATION_MISMATCH", "The attestation names another verification report than the manifest");
        }
    }
}
