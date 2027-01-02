package com.ebenyra.identitye2e;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** A synthetic ES256 authenticator with its browser. It exists in the tests only. */
final class Authenticator {

    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();

    private final KeyPair key;
    final byte[] credentialId = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    String origin = IdentityStack.ORIGIN;
    String relyingParty = IdentityStack.RP_ID;
    boolean userVerified = true;
    long counter = 1;

    Authenticator() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            key = generator.generateKeyPair();
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    String create(String challenge) {
        ECPublicKey publicKey = (ECPublicKey) key.getPublic();
        ByteArrayOutputStream cose = new ByteArrayOutputStream();
        head(cose, 5, 5);
        integer(cose, 1);
        integer(cose, 2);
        integer(cose, 3);
        integer(cose, -7);
        integer(cose, -1);
        integer(cose, 1);
        integer(cose, -2);
        bytes(cose, fixed(publicKey.getW().getAffineX().toByteArray()));
        integer(cose, -3);
        bytes(cose, fixed(publicKey.getW().getAffineY().toByteArray()));
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.writeBytes(authenticatorData(true));
        data.writeBytes(new byte[16]);
        data.writeBytes(
                ByteBuffer.allocate(2).putShort((short) credentialId.length).array());
        data.writeBytes(credentialId);
        data.writeBytes(cose.toByteArray());
        ByteArrayOutputStream attestation = new ByteArrayOutputStream();
        head(attestation, 5, 3);
        text(attestation, "fmt");
        text(attestation, "none");
        text(attestation, "attStmt");
        head(attestation, 5, 0);
        text(attestation, "authData");
        bytes(attestation, data.toByteArray());
        return response(Map.of(
                "clientDataJSON", URL.encodeToString(clientData("webauthn.create", challenge)),
                "attestationObject", URL.encodeToString(attestation.toByteArray())));
    }

    String get(String challenge) {
        byte[] client = clientData("webauthn.get", challenge);
        byte[] data = authenticatorData(false);
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(key.getPrivate());
            signature.update(data);
            signature.update(MessageDigest.getInstance("SHA-256").digest(client));
            return response(Map.of(
                    "clientDataJSON", URL.encodeToString(client),
                    "authenticatorData", URL.encodeToString(data),
                    "signature", URL.encodeToString(signature.sign())));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String response(Map<String, String> parts) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("id", URL.encodeToString(credentialId));
        answer.put("rawId", URL.encodeToString(credentialId));
        answer.put("type", "public-key");
        answer.put("response", parts);
        answer.put("clientExtensionResults", Map.of());
        return IdentityStack.JSON.writeValueAsString(answer);
    }

    private byte[] clientData(String type, String challenge) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        data.put("challenge", URL.encodeToString(challenge.getBytes(StandardCharsets.UTF_8)));
        data.put("origin", origin);
        data.put("crossOrigin", false);
        return IdentityStack.JSON.writeValueAsString(data).getBytes(StandardCharsets.UTF_8);
    }

    /** Flags: user present, user verified, attested credential data. */
    private byte[] authenticatorData(boolean attested) {
        try {
            byte flags = (byte) (0x01 | (userVerified ? 0x04 : 0) | (attested ? 0x40 : 0));
            return ByteBuffer.allocate(37)
                    .put(MessageDigest.getInstance("SHA-256").digest(relyingParty.getBytes(StandardCharsets.UTF_8)))
                    .put(flags)
                    .putInt((int) counter)
                    .array();
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] fixed(byte[] value) {
        byte[] result = new byte[32];
        int length = Math.min(value.length, 32);
        System.arraycopy(value, value.length - length, result, 32 - length, length);
        return Arrays.copyOf(result, 32);
    }

    /** The head of a CBOR item, for lengths below 65536. */
    private static void head(ByteArrayOutputStream out, int major, int value) {
        if (value < 24) {
            out.write((major << 5) | value);
        } else if (value < 256) {
            out.write((major << 5) | 24);
            out.write(value);
        } else {
            out.write((major << 5) | 25);
            out.write(value >>> 8);
            out.write(value & 255);
        }
    }

    private static void integer(ByteArrayOutputStream out, int value) {
        head(out, value < 0 ? 1 : 0, value < 0 ? -1 - value : value);
    }

    private static void bytes(ByteArrayOutputStream out, byte[] value) {
        head(out, 2, value.length);
        out.writeBytes(value);
    }

    private static void text(ByteArrayOutputStream out, String value) {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        head(out, 3, encoded.length);
        out.writeBytes(encoded);
    }
}
