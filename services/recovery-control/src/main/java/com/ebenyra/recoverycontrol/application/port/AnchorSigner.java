package com.ebenyra.recoverycontrol.application.port;

/**
 * Signs commitments with the anchor key. It is not the state key, and it signs nothing else. Only a sandbox adapter
 * exists; production custody of this key is not selected.
 */
public interface AnchorSigner {

    boolean available();

    /** Base64 of an Ed25519 signature over exactly these bytes. */
    String sign(byte[] commitment);
}
