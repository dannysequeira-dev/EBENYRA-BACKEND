package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Invitations of staff and the use of signed statements. */
public interface Invitations {

    /**
     * @param tenantId null for the platform
     * @param inviter null for an invitation of the bootstrap
     * @param approver the second person of an invitation that needs two, or null
     * @param resetSubject the subject whose methods this enrolment replaces after a reset, or null
     * @param handoverDigest of the code that the approver of a reset hands over outside the mailbox, or null
     * @param secret the pending factor secret; null until prepared
     */
    record Invitation(
            UUID id,
            UUID tenantId,
            String email,
            List<String> grants,
            UUID inviter,
            UUID approver,
            UUID resetSubject,
            String handoverDigest,
            SecretSealer.Sealed secret) {
        public Invitation {
            grants = List.copyOf(grants);
        }

        public boolean bootstrap() {
            return inviter == null;
        }
    }

    void create(Invitation invitation, String tokenDigest, long epoch, Instant now, Instant until);

    /** As {@link #waiting}, without holding it: to learn which rows to lock first. */
    Optional<Invitation> peek(String tokenDigest, long epoch, Instant now);

    /** The invitation that still waits, locked until the transaction ends. */
    Optional<Invitation> waiting(String tokenDigest, long epoch, Instant now);

    void prepare(UUID id, SecretSealer.Sealed secret);

    void accepted(UUID id, UUID subjectId, Instant now);

    /** Voids every enrolment after a reset of this subject that still waits. */
    void voidResets(UUID subjectId, Instant now);

    void voided(UUID id, Instant now);

    /** Records the use of a statement; false when it was used, or the epoch was bootstrapped. */
    boolean useStatement(UUID statementId, String purpose, long epoch, Instant now);

    int statementsUsedSince(Instant since);

    /** Removes invitations that expired without acceptance. */
    void purge(Instant now);
}
