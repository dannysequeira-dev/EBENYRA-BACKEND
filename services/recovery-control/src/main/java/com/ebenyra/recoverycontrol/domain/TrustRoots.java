package com.ebenyra.recoverycontrol.domain;

import java.util.regex.Pattern;
import java.util.stream.Stream;

/** The key digests of one pair of roots. Two roots are two keys, or one signature would count twice. */
public record TrustRoots(String technical, String financial) {

    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");

    public TrustRoots {
        requireFingerprint(technical);
        requireFingerprint(financial);
        if (technical.equals(financial)) {
            throw TrustRules.refused("The two roots must be different keys");
        }
    }

    Stream<String> digests() {
        return Stream.of(technical, financial);
    }

    static void requireFingerprint(String value) {
        if (value == null || !FINGERPRINT.matcher(value).matches()) {
            throw TrustRules.refused("A root fingerprint is 64 lowercase hexadecimal characters");
        }
    }
}
