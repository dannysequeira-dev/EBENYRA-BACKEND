package com.ebenyra.playeraccount.domain;

/** What a person sees who did not ask to reveal: the first letter, and of a mail address the domain. */
public final class Masking {

    private Masking() {}

    public static String mask(String name, String value) {
        if (value == null || value.isEmpty()) {
            return "***";
        }
        int at = value.lastIndexOf('@');
        if (name.endsWith("email") && at > 0) {
            return value.charAt(0) + "***" + value.substring(at);
        }
        if (name.endsWith("telephone") && value.length() > 4) {
            return "***" + value.substring(value.length() - 2);
        }
        return value.charAt(0) + "***";
    }
}
