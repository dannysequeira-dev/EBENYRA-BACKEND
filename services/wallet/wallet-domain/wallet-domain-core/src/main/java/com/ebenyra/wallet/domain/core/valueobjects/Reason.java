package com.ebenyra.wallet.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.Problem;

/** The stated reason of a freeze or of a release request. It is stored as evidence. */
public record Reason(String text) {

    private static final int MAX_LENGTH = 200;

    public Reason {
        if (text == null || text.isBlank() || text.length() > MAX_LENGTH) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of up to 200 characters is required");
        }
    }
}
