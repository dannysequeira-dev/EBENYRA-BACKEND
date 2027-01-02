package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.identity.application.port.DecisionSeal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA-256 under the active key. Earlier keys are kept by the operator to compare earlier records. */
public final class HmacDecisionSeal implements DecisionSeal {

    private final SecretKeySpec key;
    private final int version;

    public HmacDecisionSeal(Map<Integer, String> keys, int activeVersion) {
        String encoded = keys.get(activeVersion);
        byte[] secret = encoded == null || encoded.isBlank()
                ? new byte[0]
                : Base64.getDecoder().decode(encoded);
        if (secret.length < 32) {
            throw new IllegalStateException(
                    "ebenyra.identity.decision-keys needs base64 of at least 32 bytes for the active version");
        }
        this.key = new SecretKeySpec(secret, "HmacSHA256");
        this.version = activeVersion;
    }

    @Override
    public String seal(String requestHash) {
        if (requestHash == null) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return "hmac" + version + ":"
                    + HexFormat.of().formatHex(mac.doFinal(requestHash.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("HMAC-SHA-256 is not available", unavailable);
        }
    }
}
