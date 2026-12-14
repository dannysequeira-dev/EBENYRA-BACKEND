package com.ebenyra.archfixtures.violations.secrettrust;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import javax.crypto.Cipher;

public final class SigningVerifier {

    public byte[] sign(byte[] statement, PrivateKey key) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(key);
        signature.update(statement);
        return signature.sign();
    }

    public KeyPair pair() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    public KeyStore store() throws GeneralSecurityException {
        return KeyStore.getInstance("PKCS12");
    }

    public Cipher cipher() throws GeneralSecurityException {
        return Cipher.getInstance("AES/GCM/NoPadding");
    }
}
