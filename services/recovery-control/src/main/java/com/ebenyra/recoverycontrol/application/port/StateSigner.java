package com.ebenyra.recoverycontrol.application.port;

/**
 * Signs state statements with the state key of the control plane. It signs nothing else, and no
 * signature of it authorizes anything: reopening needs the two authority keys, which never enter the
 * system.
 *
 * <p>Only an adapter for the sandbox exists. Production custody of this key is not selected.
 */
public interface StateSigner {

    boolean available();

    /** Base64 of an Ed25519 signature over exactly these bytes. */
    String sign(byte[] statement);
}
