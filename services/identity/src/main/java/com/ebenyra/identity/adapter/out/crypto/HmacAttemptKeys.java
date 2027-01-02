package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.identity.application.port.AttemptKeys;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA-256 under a runtime secret. A change of the secret starts every count again. */
public final class HmacAttemptKeys implements AttemptKeys {

    private final SecretKeySpec key;

    public HmacAttemptKeys(String secret) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("ebenyra.identity.attempt-secret needs at least 32 characters");
        }
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    @Override
    public String of(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-256 is not available", unavailable);
        }
    }
}
