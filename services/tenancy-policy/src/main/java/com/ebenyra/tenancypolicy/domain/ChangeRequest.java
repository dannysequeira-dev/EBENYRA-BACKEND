package com.ebenyra.tenancypolicy.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The exact change that a second person decides on. The digest covers the action and every field.
 *
 * @param tenantId null for a change of the platform
 * @param bookId null for a change that is not of one book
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
        Instant expiresAt) {

    public ChangeRequest {
        content = Map.copyOf(content);
    }
}
