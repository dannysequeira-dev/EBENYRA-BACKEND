package com.ebenyra.archfixtures.modular.violations.domainsecrets.domain.service.handlers;

import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;

public final class SigningHandler {

    public byte[] sign(Signature signature, PrivateKey key) throws GeneralSecurityException {
        signature.initSign(key);
        return signature.sign();
    }
}
