package com.ebenyra.common.recoverytrust;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * An {@code ebenyra-recovery-trust/1} statement as a service reads it: the authority keys of one
 * environment and deployment. It says nothing about who signed it; {@link ReopeningVerifier} checks
 * the two root signatures first.
 */
public record RecoveryTrust(
        String environment, String deployment, long version, List<Authority> keys, Optional<List<String>> nextRoots) {

    public static final String TYPE = "ebenyra-recovery-trust/1";

    /**
     * One version of an authority key.
     *
     * @param publicKey Base64 of the X.509 SubjectPublicKeyInfo
     * @param keyDigest SHA-256 of the 32 key bytes
     */
    public record Authority(
            String principal,
            String subject,
            String role,
            String keyId,
            long keyVersion,
            String publicKey,
            String keyDigest,
            Instant notBefore,
            Instant notAfter) {}

    private static final int MAX_BYTES = 65_536;
    private static final List<String> HEADER = List.of("environment", "deployment", "version", "previous-digest");
    private static final List<String> BLOCK =
            List.of("principal", "subject", "role", "key-id", "key-version", "public-key", "not-before", "not-after");
    private static final List<String> NEXT_ROOTS = List.of("next-technical-root", "next-financial-root");
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]{0,8}");

    public RecoveryTrust {
        keys = List.copyOf(keys);
    }

    public static RecoveryTrust parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw ReopeningVerifier.refused("The trust document is too large");
        }
        int lines = 0;
        for (byte value : bytes) {
            if (value == '\n') {
                lines++;
            }
        }
        int afterHeader = lines - 1 - HEADER.size();
        int trailing = afterHeader < 0 ? -1 : afterHeader % BLOCK.size();
        if (trailing != 0 && trailing != NEXT_ROOTS.size()) {
            throw ReopeningVerifier.refused("The trust document does not hold whole key blocks");
        }
        int blocks = afterHeader / BLOCK.size();
        List<String> names = new ArrayList<>(HEADER);
        for (int i = 0; i < blocks; i++) {
            names.addAll(BLOCK);
        }
        if (trailing != 0) {
            names.addAll(NEXT_ROOTS);
        }
        List<CanonicalStatement.Field> fields =
                CanonicalStatement.parse(bytes, TYPE, names).fields();
        List<Authority> keys = new ArrayList<>();
        for (int i = 0; i < blocks; i++) {
            keys.add(authority(fields, HEADER.size() + i * BLOCK.size()));
        }
        Optional<List<String>> nextRoots = trailing == 0
                ? Optional.empty()
                : Optional.of(List.of(
                        fields.get(fields.size() - 2).value(), fields.getLast().value()));
        return new RecoveryTrust(
                fields.get(0).value(),
                fields.get(1).value(),
                number(fields.get(2).value()),
                keys,
                nextRoots);
    }

    private static Authority authority(List<CanonicalStatement.Field> fields, int start) {
        String text = fields.get(start + 5).value();
        byte[] der;
        try {
            der = Base64.getUrlDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw ReopeningVerifier.refused("A public key is unpadded base64url");
        }
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(der).equals(text)) {
            throw ReopeningVerifier.refused("A public key is unpadded base64url");
        }
        String publicKey = Base64.getEncoder().encodeToString(der);
        return new Authority(
                fields.get(start).value(),
                fields.get(start + 1).value(),
                fields.get(start + 2).value(),
                fields.get(start + 3).value(),
                number(fields.get(start + 4).value()),
                publicKey,
                SignedStatements.keyDigest(publicKey),
                time(fields.get(start + 6).value()),
                time(fields.get(start + 7).value()));
    }

    private static long number(String text) {
        if (!NUMBER.matcher(text).matches()) {
            throw ReopeningVerifier.refused("A version is a positive number without leading zeros");
        }
        return Long.parseLong(text);
    }

    private static Instant time(String text) {
        return StatementTimes.parse(text)
                .orElseThrow(() -> ReopeningVerifier.refused("A time is an RFC 3339 UTC time to the second"));
    }
}
