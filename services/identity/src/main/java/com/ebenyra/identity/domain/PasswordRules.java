package com.ebenyra.identity.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.text.Normalizer;
import java.util.Locale;

/**
 * NIST SP 800-63B-4 3.1.1.2: a minimum and a maximum length and a blocklist, and no composition rule. The list of
 * common passwords is a port; what derives from the context is judged here.
 */
public final class PasswordRules {

    public static final int MAXIMUM = 128;

    private PasswordRules() {}

    /** The form that is hashed and compared. */
    public static String normalize(String password) {
        if (password == null || password.length() > 4 * MAXIMUM) {
            throw Problem.invalid("PASSWORD_LENGTH", "The password has an unacceptable length");
        }
        return Normalizer.normalize(password, Normalizer.Form.NFC);
    }

    public static void require(String normalized, Audience audience, LoginName name) {
        int length = normalized.codePointCount(0, normalized.length());
        if (length < audience.minimumPassword() || length > MAXIMUM) {
            throw Problem.invalid("PASSWORD_LENGTH", "The password has an unacceptable length");
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        String local = name.value().substring(0, name.value().indexOf('@'));
        boolean contextual = lower.equals(name.value())
                || (local.length() >= 4 && lower.replace(local, "").length() < 6)
                || lower.replace("ebenyra", "").length() < 6
                || lower.codePoints().distinct().count() < 3
                || sequential(lower);
        if (contextual) {
            throw refused();
        }
    }

    public static Problem refused() {
        return Problem.invalid("PASSWORD_TOO_COMMON", "This password is too easy to guess");
    }

    private static boolean sequential(String text) {
        int step = text.charAt(1) - text.charAt(0);
        for (int i = 2; i < text.length(); i++) {
            if (text.charAt(i) - text.charAt(i - 1) != step) {
                return false;
            }
        }
        return Math.abs(step) == 1;
    }
}
