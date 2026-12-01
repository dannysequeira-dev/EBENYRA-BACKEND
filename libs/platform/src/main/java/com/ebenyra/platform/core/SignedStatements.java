package com.ebenyra.platform.core;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Verification of Ed25519 signatures with the cryptography of the JDK. Public keys are Base64 of
 * their X.509 SubjectPublicKeyInfo. Nothing here creates a signature or holds a private key.
 */
public final class SignedStatements {

    private static final String ALGORITHM = "Ed25519";

    private SignedStatements() {}

    private static PublicKey publicKey(String encoded) {
        try {
            return KeyFactory.getInstance(ALGORITHM)
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(encoded)));
        } catch (IllegalArgumentException | InvalidKeySpecException e) {
            throw Problem.invalid("INVALID_PUBLIC_KEY", "The public key is not an Ed25519 public key");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Ed25519 is unavailable", e);
        }
    }

    /**
     * Identifies the key itself, whatever text it arrived as, so that one key cannot be registered
     * twice under two names.
     */
    public static String keyDigest(String encodedKey) {
        return HexFormat.of().formatHex(Digests.sha256(publicKey(encodedKey).getEncoded()));
    }

    /** False for a wrong, damaged or unreadable signature. An unreadable key is refused. */
    public static boolean verifies(byte[] statement, String encodedSignature, String encodedKey) {
        PublicKey key = publicKey(encodedKey);
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(key);
            verifier.update(statement);
            byte[] signature = Base64.getDecoder().decode(encodedSignature);
            // One signature has one text: the decoder alone also accepts it without padding.
            if (signature.length != 64
                    || !Base64.getEncoder().encodeToString(signature).equals(encodedSignature)) {
                return false;
            }
            return verifier.verify(signature);
        } catch (IllegalArgumentException e) {
            return false;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Ed25519 is unavailable", e);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
