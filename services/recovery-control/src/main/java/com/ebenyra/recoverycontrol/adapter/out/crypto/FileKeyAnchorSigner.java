package com.ebenyra.recoverycontrol.adapter.out.crypto;

import com.ebenyra.recoverycontrol.application.port.AnchorSigner;

/**
 * <strong>Sandbox and tests only.</strong> Signs commitments with an Ed25519 anchor key read from a PKCS#8 file, with the
 * rules of {@link FileKeyStateSigner}: the sandbox only, a key held in the memory of this process, no custody. It is a
 * different key from the state key, on purpose.
 */
public final class FileKeyAnchorSigner implements AnchorSigner {

    private final FileKeyStateSigner delegate;

    public FileKeyAnchorSigner(String environment, String keyFile) {
        this.delegate = new FileKeyStateSigner(environment, keyFile);
    }

    @Override
    public boolean available() {
        return delegate.available();
    }

    @Override
    public String sign(byte[] commitment) {
        return delegate.sign(commitment);
    }
}
