package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.identity.application.port.OneTimeCodes;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.OptionalLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * TOTP of RFC 6238 over the HMAC of the JDK (ADR-029): HMAC-SHA-1, six digits, steps of 30 seconds, which is what
 * authenticator applications take. Tested with the vectors of the RFC.
 */
public final class Rfc6238Codes implements OneTimeCodes {

    private static final int STEP_SECONDS = 30;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private final SecureRandom random = new SecureRandom();

    @Override
    public byte[] newSecret() {
        byte[] secret = new byte[20];
        random.nextBytes(secret);
        return secret;
    }

    @Override
    public String text(byte[] secret) {
        StringBuilder text = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte value : secret) {
            buffer = (buffer << 8) | (value & 0xff);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                text.append(ALPHABET.charAt((buffer >>> bits) & 31));
            }
        }
        if (bits > 0) {
            text.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        }
        return text.toString();
    }

    /** The newest matching step, so that a code is not accepted a second time through a neighbour. */
    @Override
    public OptionalLong step(byte[] secret, String code, Instant now) {
        long current = Math.floorDiv(now.getEpochSecond(), STEP_SECONDS);
        byte[] given = code.getBytes(StandardCharsets.UTF_8);
        for (long step = current + 1; step >= current - 1; step--) {
            if (MessageDigest.isEqual(given, code(secret, step, 6).getBytes(StandardCharsets.UTF_8))) {
                return OptionalLong.of(step);
            }
        }
        return OptionalLong.empty();
    }

    @Override
    public String newRecoveryCode() {
        byte[] bytes = new byte[10];
        random.nextBytes(bytes);
        return text(bytes);
    }

    /** RFC 4226 over the number of the step. */
    public static String code(byte[] secret, long step, int digits) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ByteBuffer.wrap(hash, offset, 4).getInt() & 0x7fffffff;
            int modulus = 1;
            for (int i = 0; i < digits; i++) {
                modulus *= 10;
            }
            String text = Integer.toString(binary % modulus);
            return "0".repeat(digits - text.length()) + text;
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-1 is not available", unavailable);
        }
    }
}
