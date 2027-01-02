package com.ebenyra.identity.application.port;

/** Checks of a signature under a public key that the database holds: the tenant recovery key. */
public interface Signatures {

    /** @param publicKey base64 of an Ed25519 key in X.509 form; false for anything that does not verify */
    boolean verifies(String publicKey, String text, String signature);
}
