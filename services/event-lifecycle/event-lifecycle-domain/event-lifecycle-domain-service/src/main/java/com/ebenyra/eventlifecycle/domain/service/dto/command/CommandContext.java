package com.ebenyra.eventlifecycle.domain.service.dto.command;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;
import java.util.regex.Pattern;

/** Who asks for a change in which scope, why, and the key that makes a repeat harmless. */
public record CommandContext(UUID tenantId, UUID bookId, String actor, String idempotencyKey, String reason) {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,160}");

    public CommandContext {
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed idempotency key is required");
        }
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
    }
}
