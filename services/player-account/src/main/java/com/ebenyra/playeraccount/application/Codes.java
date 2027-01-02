package com.ebenyra.playeraccount.application;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.regex.Pattern;

/** Reason codes and identifiers that a request names. Free text of a reason stays in the audit record only. */
final class Codes {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");

    private Codes() {}

    static String code(String value) {
        if (value == null || !CODE.matcher(value).matches()) {
            throw Problem.invalid("INVALID_REASON_CODE", "A reason code is required");
        }
        return value;
    }

    static <T> T required(T value, String name) {
        if (value == null) {
            throw Problem.invalid("INVALID_REQUEST", name + " is required");
        }
        return value;
    }
}
