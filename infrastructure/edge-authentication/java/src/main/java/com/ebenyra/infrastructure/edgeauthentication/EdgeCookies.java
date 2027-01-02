package com.ebenyra.infrastructure.edgeauthentication;

import java.time.Duration;
import java.util.Locale;

/** The cookies of the edge: Secure, HttpOnly, {@code __Host-}, path {@code /}, no domain. */
public final class EdgeCookies {

    private EdgeCookies() {}

    public static String session(EdgeAudience audience) {
        return "__Host-ebenyra-" + audience.name().toLowerCase(Locale.ROOT);
    }

    public static String device(EdgeAudience audience) {
        return session(audience) + "-device";
    }

    public static String preLogin(EdgeAudience audience) {
        return session(audience) + "-prelogin";
    }

    /** A {@code Set-Cookie} value; {@code life} null is a cookie of the browser session, zero removes it. */
    public static String set(String name, String value, Duration life, boolean lax) {
        return name + "=" + value + "; Path=/; Secure; HttpOnly; SameSite=" + (lax ? "Lax" : "Strict")
                + (life == null ? "" : "; Max-Age=" + life.toSeconds());
    }

    public static String remove(String name) {
        return set(name, "", Duration.ZERO, false);
    }
}
