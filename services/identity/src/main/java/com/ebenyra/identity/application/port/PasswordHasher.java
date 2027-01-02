package com.ebenyra.identity.application.port;

import com.ebenyra.identity.domain.Audience;
import java.time.Duration;
import java.util.UUID;

/**
 * Argon2id with a bounded number of concurrent hashes. Beyond it the request is refused and nothing weaker is used.
 */
public interface PasswordHasher {

    /** @param realmId null when no tenant is concerned */
    String hash(String password, Audience audience, UUID realmId);

    /** @param encoded null for an unknown name: the same work is done and the answer is false */
    boolean matches(String password, String encoded, Audience audience, UUID realmId);

    /** Whether the stored form was made with other parameters. */
    boolean outdated(String encoded);

    /** How long a verification can take here when every place is busy, estimated from the cost of one. */
    Duration slowest();
}
