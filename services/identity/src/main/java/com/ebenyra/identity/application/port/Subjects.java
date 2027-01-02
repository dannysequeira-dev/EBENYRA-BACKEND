package com.ebenyra.identity.application.port;

import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Realms, subjects, login names, passwords and one-time tokens. */
public interface Subjects {

    record Realm(UUID id, Audience audience, UUID tenantId) {}

    record Subject(UUID id, UUID realmId, SubjectState state, long version, long credentialVersion, String email) {}

    /** @param host null for a mailed link and for staff */
    record Token(UUID subjectId, long credentialVersion, String host) {}

    Realm staffRealm();

    /** The player realm of a tenant under this identifier, created on first use; empty when either is taken. */
    Optional<Realm> playerRealm(UUID realmId, UUID tenantId);

    Optional<Subject> verified(UUID realmId, String email);

    Optional<Subject> pending(UUID realmId, String email);

    void createPending(UUID id, UUID realmId, String email, Instant now, Instant expiresAt);

    /** A later end of the time to complete a registration. */
    void renewPending(UUID id, Instant expiresAt);

    /** The subject as it is, without holding it: for reads of one snapshot. */
    Optional<Subject> find(UUID id);

    /** Holds the subject until the transaction ends. */
    Optional<Subject> lock(UUID id);

    void verifyName(UUID id, Instant now);

    /** A new version of the subject, for a change that a fact states. */
    long change(UUID id, SubjectState state);

    /** Raises the credential version, so that nothing that was issued for the methods as they were still counts. */
    void newCredentialVersion(UUID id);

    Optional<String> passwordHash(UUID subjectId);

    /** Writes the password and raises the credential version, which voids every outstanding token. */
    void storePassword(UUID subjectId, String hash, String termsVersion, Instant now);

    /** The same password under new parameters: nothing is voided. */
    void rehash(UUID subjectId, String oldHash, String newHash);

    void createToken(String digest, String purpose, UUID subjectId, long credentialVersion, long epoch, Instant until);

    /** A token that works at one host only. */
    void createHostToken(String digest, String purpose, Subject subject, long epoch, Instant until, String host);

    Optional<Token> findToken(String digest, String purpose, long epoch, Instant now);

    /** Consumes the token; empty for every caller but the first. */
    Optional<Token> consumeToken(String digest, String purpose, long epoch, Instant now);

    void voidTokens(UUID subjectId);

    /** A pending subject of a provider sign-in: the address is a hint and reserves nothing. */
    void createFederatedPending(UUID id, UUID realmId, String hint, Instant now, Instant expiresAt);

    void dropPassword(UUID subjectId);

    /** Removes used and expired tokens and expires abandoned registrations, which frees their names. */
    void purge(Instant now);

    /** A new epoch: every active subject waits for renewal, and every token is void. */
    int distrustAll();
}
