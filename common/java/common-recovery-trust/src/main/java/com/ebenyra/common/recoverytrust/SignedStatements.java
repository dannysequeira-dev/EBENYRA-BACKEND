package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;

/**
 * Verification of Ed25519 signatures with the cryptography of the JDK. Public keys are Base64 of
 * their X.509 SubjectPublicKeyInfo. Nothing here creates a signature or holds a private key.
 *
 * <p>Every key passes one acceptance check: exactly an Ed25519 SubjectPublicKeyInfo, written one
 * way, with a canonically encoded coordinate that is not that of a small-order point. For a
 * small-order key a signature can be made without any private key. The check compares bytes and does
 * no curve arithmetic, so it does not refuse a key that only has a small-order component.
 */
public final class SignedStatements {

    private static final String ALGORITHM = "Ed25519";

    /** Everything before the key itself: the Ed25519 identifier, without parameters, and 32 bytes. */
    private static final byte[] SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    private static final int KEY_BYTES = 32;

    /** The prime of the field, 2^255 - 19. A canonical encoding has a coordinate below it. */
    private static final BigInteger FIELD_PRIME = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));

    /**
     * The y coordinates of the eight points of small order, little endian with the sign bit clear, so
     * that either sign is refused.
     */
    private static final Set<String> SMALL_ORDER_COORDINATES = Set.of(
            "0100000000000000000000000000000000000000000000000000000000000000",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "0000000000000000000000000000000000000000000000000000000000000000",
            "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
            "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a");

    private SignedStatements() {}

    private static Problem invalidKey() {
        return Problem.invalid("INVALID_PUBLIC_KEY", "The public key is not an acceptable Ed25519 public key");
    }

    /** The 32 bytes of a key that may be used, or a refusal. */
    private static byte[] acceptedKey(byte[] der, String encoded) {
        if (der.length != SPKI_PREFIX.length + KEY_BYTES
                || !Arrays.equals(der, 0, SPKI_PREFIX.length, SPKI_PREFIX, 0, SPKI_PREFIX.length)
                || !Base64.getEncoder().encodeToString(der).equals(encoded)) {
            throw invalidKey();
        }
        byte[] key = Arrays.copyOfRange(der, SPKI_PREFIX.length, der.length);
        byte[] coordinate = key.clone();
        coordinate[KEY_BYTES - 1] &= 0x7f;
        if (SMALL_ORDER_COORDINATES.contains(HexFormat.of().formatHex(coordinate))
                || littleEndian(coordinate).compareTo(FIELD_PRIME) >= 0) {
            throw invalidKey();
        }
        return key;
    }

    private static BigInteger littleEndian(byte[] value) {
        byte[] reversed = new byte[value.length];
        for (int i = 0; i < value.length; i++) {
            reversed[i] = value[value.length - 1 - i];
        }
        return new BigInteger(1, reversed);
    }

    private static byte[] decoded(String encoded) {
        try {
            return Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw invalidKey();
        }
    }

    private static PublicKey publicKey(String encoded) {
        byte[] der = decoded(encoded);
        acceptedKey(der, encoded);
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(der));
        } catch (InvalidKeySpecException e) {
            throw invalidKey();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Ed25519 is unavailable", e);
        }
    }

    /**
     * Identifies the key itself: SHA-256 of its 32 bytes. An accepted key has one encoding, so one
     * key cannot be registered twice under two names.
     */
    public static String keyDigest(String encodedKey) {
        return HexFormat.of().formatHex(Digests.sha256(acceptedKey(decoded(encodedKey), encodedKey)));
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
