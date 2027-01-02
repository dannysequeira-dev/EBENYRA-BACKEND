package com.ebenyra.playeraccount.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.domain.Principal;
import java.util.regex.Pattern;

/** Who asks for a change, why, and the key that makes a repeat harmless. */
public record Command(Principal actor, String idempotencyKey, String reason) {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    public Command {
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed idempotency key is required");
        }
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
    }
}
