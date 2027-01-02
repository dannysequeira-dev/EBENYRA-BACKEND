package com.ebenyra.identity.application.port;

import java.util.Optional;

/** The checks of WebAuthn: origin, relying party, challenge, user verification and signature. */
public interface PasskeyVerifier {

    record Registered(byte[] credentialId, byte[] data, long signCount) {
        public Registered {
            credentialId = credentialId.clone();
            data = data.clone();
        }

        @Override
        public byte[] credentialId() {
            return credentialId.clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    boolean available();

    String relyingParty();

    /** Empty unless the response answers this challenge with user verification at a configured origin. */
    Optional<Registered> register(String response, String challenge);

    /** The credential that the response names; empty for an unreadable response. */
    Optional<byte[]> credentialId(String response);

    /** The new counter; empty unless the registered key signed this challenge with user verification. */
    Optional<Long> verify(String response, String challenge, byte[] data, long signCount);
}
