package com.ebenyra.experiencequery.domain;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.time.Instant;
import java.util.UUID;

/**
 * What one live connection may read: one book, as the caller that opened it, until it expires or is revoked.
 *
 * @param credentialSha256 the credential that opened it; the session ends with that credential
 */
public record RealtimeSession(
        UUID id, Scope scope, String caller, String credentialSha256, Instant expiresAt, Instant revokedAt) {

    public boolean liveAt(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }
}
