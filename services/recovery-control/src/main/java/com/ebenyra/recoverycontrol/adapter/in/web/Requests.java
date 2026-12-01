package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.platform.core.Problem;
import java.util.Base64;
import java.util.regex.Pattern;

/** The shape checks and limits that the controllers share. */
final class Requests {

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    /** A technical bound, applied before anything is decoded. */
    private static final int MAX_TEXT = 100_000;

    private Requests() {}

    static byte[] bytes(String base64) {
        if (base64 == null || base64.isEmpty() || base64.length() > MAX_TEXT) {
            throw invalid("A required value is missing or too large");
        }
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw invalid("A value is not Base64");
        }
    }

    static String digest(String value) {
        if (value == null || !DIGEST.matcher(value).matches()) {
            throw invalid("A digest is 64 lowercase hexadecimal characters");
        }
        return value;
    }

    private static Problem invalid(String reason) {
        return Problem.invalid("INVALID_REQUEST", reason);
    }
}
