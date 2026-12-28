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
        UUID id,
        Scope scope,
        String caller,
        String credentialSha256,
        Instant expiresAt,
        Instant revokedAt,
        Audience audience) {

    /** Who a session is for, and the permission its opener needs for as long as it is used. */
    public enum Audience {
        PLAYER("experience:read"),
        STAFF("trading:ticker");

        private final String permission;

        Audience(String permission) {
            this.permission = permission;
        }

        public String permission() {
            return permission;
        }
    }

    public boolean liveAt(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }
}
