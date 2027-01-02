package com.ebenyra.tenancypolicy.application.port;

/** The two offline authority keys of the release (ADR-032). They are never read from the configuration. */
public interface AuthorityKeys {

    /** True when the first signature verifies with the first key and the second with the second (Ed25519, base64). */
    boolean signed(String statement, String first, String second);
}
