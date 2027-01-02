package com.ebenyra.tenancypolicy.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The exact change that a second person decides on. The digest covers the action and every field.
 *
 * @param tenantId null for a change of the platform
 * @param bookId null for a change that is not of one book
 * @param requesterScope the scope kind of the context of the requester, which tells the namespace of the name: null for
 *     a request of a workload of before human commands, which nobody may decide on
 */
public record ChangeRequest(
        UUID id,
        UUID tenantId,
        UUID bookId,
        ChangeAction action,
        Map<String, String> content,
        String digest,
        String requester,
        String state,
        long epoch,
        Instant expiresAt,
        String requesterScope) {

    public ChangeRequest {
        content = Map.copyOf(content);
    }
}
