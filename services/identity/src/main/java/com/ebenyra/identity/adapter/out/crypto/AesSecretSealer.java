package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.SecretSealer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM of the JDK with the owner and the key version as associated data. New secrets use the current version;
 * older versions stay readable while their keys are configured. Custody and rotation in production are open (RB-2).
 */
public final class AesSecretSealer implements SecretSealer {

    private static final int IV = 12;

    private final Map<Integer, SecretKeySpec> keys = new HashMap<>();
    private final int current;
    private final SecureRandom random = new SecureRandom();

    /** @param encoded base64 keys of 32 bytes by version; blank entries are no keys */
    public AesSecretSealer(Map<Integer, String> encoded, int current) {
        encoded.forEach((version, value) -> {
            if (value != null && !value.isBlank()) {
                byte[] key = Base64.getDecoder().decode(value);
                if (key.length != 32) {
                    throw new IllegalStateException("A factor key has 32 bytes");
                }
                keys.put(version, new SecretKeySpec(key, "AES"));
            }
        });
        this.current = current;
    }

    @Override
    public Sealed seal(byte[] secret, UUID owner) {
        byte[] iv = new byte[IV];
        random.nextBytes(iv);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, current, owner, iv, secret);
        byte[] bytes = Arrays.copyOf(iv, IV + sealed.length);
        System.arraycopy(sealed, 0, bytes, IV, sealed.length);
        return new Sealed(bytes, current);
    }

    @Override
    public byte[] open(Sealed sealed, UUID owner) {
        byte[] bytes = sealed.bytes();
        return run(
                Cipher.DECRYPT_MODE,
                sealed.keyVersion(),
                owner,
                Arrays.copyOf(bytes, IV),
                Arrays.copyOfRange(bytes, IV, bytes.length));
    }

    private byte[] run(int mode, int version, UUID owner, byte[] iv, byte[] input) {
        SecretKeySpec key = keys.get(version);
        if (key == null) {
            throw new Problem(ErrorKind.UNAVAILABLE, "FACTOR_UNAVAILABLE", "Second factors cannot be used", false);
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD((owner + "|" + version).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException refused) {
            throw new IllegalStateException("A second-factor secret cannot be opened", refused);
        }
    }
}
