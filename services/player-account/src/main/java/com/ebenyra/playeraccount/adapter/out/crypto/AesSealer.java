package com.ebenyra.playeraccount.adapter.out.crypto;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.playeraccount.application.port.Records;
import com.ebenyra.playeraccount.application.port.Sealer;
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
 * AES-256-GCM of the JDK with account, field and key version as associated data. New values use the current version;
 * older versions stay readable while their keys are configured. Custody and rotation in production are open (RB-2).
 */
public final class AesSealer implements Sealer {

    private static final int IV = 12;

    private final Map<Integer, SecretKeySpec> keys = new HashMap<>();
    private final int current;
    private final SecureRandom random = new SecureRandom();

    /** @param encoded base64 keys of 32 bytes by version; blank entries are no keys */
    public AesSealer(Map<Integer, String> encoded, int current) {
        encoded.forEach((version, value) -> {
            if (value != null && !value.isBlank()) {
                byte[] key = Base64.getDecoder().decode(value);
                if (key.length != 32) {
                    throw new IllegalStateException("A profile key has 32 bytes");
                }
                keys.put(version, new SecretKeySpec(key, "AES"));
            }
        });
        this.current = current;
    }

    @Override
    public Records.Sealed seal(String name, String value, UUID accountId) {
        byte[] iv = new byte[IV];
        random.nextBytes(iv);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, current, name, accountId, iv, value.getBytes(StandardCharsets.UTF_8));
        byte[] bytes = Arrays.copyOf(iv, IV + sealed.length);
        System.arraycopy(sealed, 0, bytes, IV, sealed.length);
        return new Records.Sealed(name, current, bytes);
    }

    @Override
    public String open(Records.Sealed sealed, UUID accountId) {
        byte[] bytes = sealed.bytes();
        return new String(
                run(
                        Cipher.DECRYPT_MODE,
                        sealed.keyVersion(),
                        sealed.name(),
                        accountId,
                        Arrays.copyOf(bytes, IV),
                        Arrays.copyOfRange(bytes, IV, bytes.length)),
                StandardCharsets.UTF_8);
    }

    private byte[] run(int mode, int version, String name, UUID accountId, byte[] iv, byte[] input) {
        SecretKeySpec key = keys.get(version);
        if (key == null) {
            throw new Problem(ErrorKind.UNAVAILABLE, "PROFILE_UNAVAILABLE", "Private fields cannot be used", false);
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD((accountId + "|" + name + "|" + version).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException refused) {
            throw new IllegalStateException("A private field cannot be opened", refused);
        }
    }
}
