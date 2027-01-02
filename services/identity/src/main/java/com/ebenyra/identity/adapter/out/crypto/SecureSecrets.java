package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.identity.application.port.Secrets;
import java.security.SecureRandom;
import java.util.Base64;

public final class SecureSecrets implements Secrets {

    private final SecureRandom random = new SecureRandom();

    @Override
    public String next() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
