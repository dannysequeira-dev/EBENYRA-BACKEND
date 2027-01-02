package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The passkeys of subjects and the challenges that they sign. */
public interface PasskeyStore {

    record Passkey(UUID id, UUID subjectId, byte[] data, long signCount) {
        public Passkey {
            data = data.clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    List<UUID> of(UUID subjectId);

    /** False when this credential is registered already. */
    boolean save(UUID id, UUID subjectId, byte[] credentialId, byte[] data, long signCount, Instant now);

    Optional<Passkey> byCredential(byte[] credentialId);

    /** True when the counter goes on: larger than the stored one, or both zero for an authenticator without one. */
    boolean used(UUID id, long signCount);

    void dropAll(UUID subjectId);

    void drop(UUID id, UUID subjectId);

    void dropOthers(UUID subjectId, UUID kept);

    /** @param subjectId null for a sign-in */
    void challenge(String digest, String purpose, UUID subjectId, long epoch, Instant until);

    /** True for the first use of a live challenge of this purpose and subject only. */
    boolean consume(String digest, String purpose, UUID subjectId, long epoch, Instant now);

    void purge(Instant now);
}
