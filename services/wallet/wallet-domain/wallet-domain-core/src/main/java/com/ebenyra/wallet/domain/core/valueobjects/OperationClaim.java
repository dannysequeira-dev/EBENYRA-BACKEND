package com.ebenyra.wallet.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.regex.Pattern;

/**
 * The fingerprint of the intent behind a money operation (ADR-019). The Wallet keeps it with the
 * first effect of the operation and refuses the same operation for another intent, without trusting
 * the database of its caller to still remember the first one.
 */
public record OperationClaim(String intentHash) {

    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");

    public OperationClaim {
        if (intentHash == null || !FINGERPRINT.matcher(intentHash).matches()) {
            throw Problem.invalid("INVALID_REQUEST", "A well-formed intent fingerprint is required");
        }
    }

    public void requireSameIntent(String recorded) {
        if (!intentHash.equals(recorded)) {
            throw Problem.conflict("OPERATION_CONFLICT", "The operation was applied for another intent");
        }
    }
}
