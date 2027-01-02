package com.ebenyra.identity.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One grant as it is asked for: a role, an access scope and an end.
 *
 * @param scopeId the book of a BOOK grant, the operator of an OPERATOR_BOOKS grant, otherwise null
 * @param expiresAt null for no end
 */
public record GrantSpec(UUID roleId, Grant.Scope scope, UUID scopeId, Instant expiresAt) {

    public GrantSpec {
        if (roleId == null
                || scope == null
                || (scope == Grant.Scope.BOOK || scope == Grant.Scope.OPERATOR_BOOKS) != (scopeId != null)) {
            throw new IllegalArgumentException("A grant names a role, a scope and what the scope needs");
        }
    }

    public UUID bookId() {
        return scope == Grant.Scope.BOOK ? scopeId : null;
    }

    public UUID operatorId() {
        return scope == Grant.Scope.OPERATOR_BOOKS ? scopeId : null;
    }

    /** As stored in an invitation or a pending change: no spaces and no commas. */
    public String encode() {
        return roleId + "|" + scope + "|" + (scopeId == null ? "" : scopeId) + "|"
                + (expiresAt == null ? "" : Long.toString(expiresAt.getEpochSecond()));
    }

    public static GrantSpec decode(String text) {
        String[] parts = text.split("\\|", -1);
        return new GrantSpec(
                UUID.fromString(parts[0]),
                Grant.Scope.valueOf(parts[1]),
                parts[2].isEmpty() ? null : UUID.fromString(parts[2]),
                parts[3].isEmpty() ? null : Instant.ofEpochSecond(Long.parseLong(parts[3])));
    }
}
