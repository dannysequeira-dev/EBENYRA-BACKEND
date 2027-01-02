package com.ebenyra.playeraccount.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Set;
import java.util.UUID;

/**
 * The person of a verified context. The name is the subject identifier of a player and the tenant reference of a member
 * of staff.
 *
 * @param accountId the account that S02 named, for a player's own account
 * @param bookId null in tenant scope
 */
public record Principal(
        String name, Kind kind, Set<String> permissions, UUID tenantId, UUID bookId, UUID accountId, Origin origin) {

    public enum Kind {
        PLAYER,
        STAFF
    }

    public record Origin(String workload, UUID decisionId, long grantVersion) {}

    public Principal {
        permissions = Set.copyOf(permissions);
    }

    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    public void require(String permission) {
        if (!has(permission)) {
            throw Problem.forbidden();
        }
    }
}
