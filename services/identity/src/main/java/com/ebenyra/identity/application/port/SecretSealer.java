package com.ebenyra.identity.application.port;

import java.util.Arrays;
import java.util.UUID;

/** Encryption of stored second-factor secrets under a versioned key that is supplied at runtime. */
public interface SecretSealer {

    record Sealed(byte[] bytes, int keyVersion) {
        public Sealed {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Sealed sealed
                    && keyVersion == sealed.keyVersion
                    && Arrays.equals(bytes, sealed.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes) + keyVersion;
        }
    }

    /** Refuses when no current key is configured. */
    Sealed seal(byte[] secret, UUID owner);

    /** Refuses when the key of that version is not configured or the content was not sealed for this owner. */
    byte[] open(Sealed sealed, UUID owner);
}
