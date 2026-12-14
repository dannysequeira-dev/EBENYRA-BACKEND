package com.ebenyra.transactions.domain.core.valueobjects;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;

/** The final refusal recorded as the verdict of an idempotency key. */
public record IntentDenial(String payloadHash, ErrorKind kind, String code, String message) {

    public Problem toProblem() {
        return new Problem(kind, code, message, false);
    }
}
