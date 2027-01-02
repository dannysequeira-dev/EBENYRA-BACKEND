package com.ebenyra.tenancypolicy.adapter.out.crypto;

import com.ebenyra.tenancypolicy.application.port.AuthorityKeys;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The two public keys that are built into the image: {@code key.one} and {@code key.two}, base64 of the X.509 form.
 * Keys marked {@code synthetic=true} count in an isolated sandbox only. Without usable keys nothing verifies.
 */
public final class Ed25519AuthorityKeys implements AuthorityKeys {

    private static final Logger LOG = LoggerFactory.getLogger(Ed25519AuthorityKeys.class);

    private final PublicKey one;
    private final PublicKey two;

    public Ed25519AuthorityKeys(Properties keys, boolean syntheticAllowed) {
        boolean refused = Boolean.parseBoolean(keys.getProperty("synthetic")) && !syntheticAllowed;
        if (refused) {
            LOG.warn("The authority keys of this image are synthetic: no statement is accepted");
        }
        PublicKey first = refused ? null : read(keys.getProperty("key.one"));
        PublicKey second = refused ? null : read(keys.getProperty("key.two"));
        if (first != null && second != null && Arrays.equals(first.getEncoded(), second.getEncoded())) {
            throw new IllegalStateException("The two authority keys are the same key");
        }
        this.one = first;
        this.two = second;
    }

    /** The keys of the classpath; no property and no file of the host is read. */
    public Ed25519AuthorityKeys(boolean syntheticAllowed) {
        this(released(), syntheticAllowed);
    }

    private static Properties released() {
        Properties keys = new Properties();
        try (InputStream resource =
                Ed25519AuthorityKeys.class.getResourceAsStream("/bootstrap/authority-keys.properties")) {
            if (resource != null) {
                keys.load(resource);
            }
        } catch (IOException unreadable) {
            throw new IllegalStateException("The authority keys cannot be read", unreadable);
        }
        return keys;
    }

    @Override
    public boolean signed(String statement, String first, String second) {
        return verified(one, statement, first) && verified(two, statement, second);
    }

    private static boolean verified(PublicKey key, String statement, String signature) {
        if (key == null || statement == null || signature == null) {
            return false;
        }
        try {
            Signature check = Signature.getInstance("Ed25519");
            check.initVerify(key);
            check.update(statement.getBytes(StandardCharsets.UTF_8));
            return check.verify(Base64.getDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException refused) {
            return false;
        }
    }

    private static PublicKey read(String encoded) {
        if (encoded == null) {
            return null;
        }
        try {
            return KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(encoded)));
        } catch (GeneralSecurityException | IllegalArgumentException unreadable) {
            throw new IllegalStateException("An authority key is not an Ed25519 public key", unreadable);
        }
    }
}
