package com.ebenyra.identity.application.port;

/**
 * What the record of decisions keeps of a request hash: an HMAC under a versioned runtime key. The hash itself is over a
 * body that may hold private values, so that an unkeyed copy of it could be guessed. The context still carries the hash
 * of F012-01; only the stored value differs.
 */
public interface DecisionSeal {

    /** The sealed value with the version of its key, or null for null. */
    String seal(String requestHash);
}
