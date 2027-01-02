package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** External identities and the sign-ins that are under way at the provider. */
public interface Federation {

    record Identity(UUID id, UUID subjectId, String issuer, Instant linkedAt) {}

    record Flow(
            String browserDigest,
            String nonce,
            String verifier,
            String host,
            String purpose,
            String sessionDigest,
            Instant expiresAt,
            long epoch) {}

    Optional<UUID> subjectOf(UUID realmId, String issuer, String externalSubject);

    /** False when the identity is already linked in the realm. */
    boolean link(Identity identity, UUID realmId, String externalSubject);

    /** The terms that the subject accepted. */
    void accepted(UUID subjectId, String termsVersion);

    List<Identity> linked(UUID subjectId);

    boolean unlink(UUID id, UUID subjectId);

    void start(String stateDigest, Flow flow);

    /** Consumes the flow; empty for every caller but the first, and after its end or in another epoch. */
    Optional<Flow> consume(String stateDigest, long epoch, Instant now);
}
