package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.CanonicalStatement;
import com.ebenyra.platform.core.Digests;
import com.ebenyra.platform.core.SignedStatements;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * An {@code ebenyra-recovery-trust/1} statement: the authority keys of one environment and
 * deployment. After the header come one block of eight lines per key, ordered by key identifier and
 * version, and optionally the two roots that may sign later documents. A key is written as unpadded
 * base64url, because a canonical value cannot hold every character of standard Base64.
 *
 * @param digest SHA-256 of the exact bytes
 */
public record TrustDocument(
        String environment,
        String deployment,
        int version,
        String previousDigest,
        List<AuthorityKey> keys,
        Optional<TrustRoots> nextRoots,
        String digest) {

    public static final String TYPE = "ebenyra-recovery-trust/1";

    /** What the first document names as its predecessor. */
    public static final String NO_PREVIOUS = "0".repeat(64);

    /** A technical bound on the work that one submission can cause. */
    private static final int MAX_BYTES = 65_536;

    private static final List<String> HEADER = List.of("environment", "deployment", "version", "previous-digest");
    private static final List<String> KEY_BLOCK =
            List.of("principal", "subject", "role", "key-id", "key-version", "public-key", "not-before", "not-after");
    private static final List<String> NEXT_ROOTS = List.of("next-technical-root", "next-financial-root");

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]{0,8}");
    private static final Pattern TIME = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");

    public TrustDocument {
        keys = List.copyOf(keys);
    }

    /** Reads the exact bytes of a document. It says nothing about who signed them. */
    public static TrustDocument parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw TrustRules.refused("The trust document is too large");
        }
        // One line is the type. The rest are the header, whole key blocks and perhaps the roots.
        int lines = 0;
        for (byte value : bytes) {
            if (value == '\n') {
                lines++;
            }
        }
        int afterHeader = lines - 1 - HEADER.size();
        int trailing = afterHeader < 0 ? -1 : afterHeader % KEY_BLOCK.size();
        if (trailing != 0 && trailing != NEXT_ROOTS.size()) {
            throw TrustRules.refused("The trust document does not hold whole key blocks");
        }
        int blocks = afterHeader / KEY_BLOCK.size();
        List<String> names = new ArrayList<>(HEADER);
        for (int i = 0; i < blocks; i++) {
            names.addAll(KEY_BLOCK);
        }
        if (trailing != 0) {
            names.addAll(NEXT_ROOTS);
        }
        List<CanonicalStatement.Field> fields =
                CanonicalStatement.parse(bytes, TYPE, names).fields();

        List<AuthorityKey> keys = new ArrayList<>();
        for (int i = 0; i < blocks; i++) {
            AuthorityKey key = key(fields, HEADER.size() + i * KEY_BLOCK.size());
            if (i > 0 && !isAfter(key, keys.getLast())) {
                throw TrustRules.refused("Keys are listed once, ordered by identifier and version");
            }
            keys.add(key);
        }
        TrustRules.requireDistinctAuthorities(keys);

        Optional<TrustRoots> nextRoots = trailing == 0
                ? Optional.empty()
                : Optional.of(new TrustRoots(
                        fields.get(fields.size() - 2).value(), fields.getLast().value()));
        String previousDigest = fields.get(3).value();
        if (!DIGEST.matcher(previousDigest).matches()) {
            throw TrustRules.refused("The previous digest is not a digest");
        }
        return new TrustDocument(
                fields.get(0).value(),
                fields.get(1).value(),
                number(fields.get(2).value()),
                previousDigest,
                keys,
                nextRoots,
                HexFormat.of().formatHex(Digests.sha256(bytes)));
    }

    private static AuthorityKey key(List<CanonicalStatement.Field> fields, int start) {
        String publicKey = publicKey(fields.get(start + 5).value());
        return new AuthorityKey(
                fields.get(start).value(),
                fields.get(start + 1).value(),
                role(fields.get(start + 2).value()),
                fields.get(start + 3).value(),
                number(fields.get(start + 4).value()),
                publicKey,
                // Refuses any key that may not become an authority key.
                SignedStatements.keyDigest(publicKey),
                time(fields.get(start + 6).value()),
                time(fields.get(start + 7).value()));
    }

    private static boolean isAfter(AuthorityKey key, AuthorityKey earlier) {
        int byId = key.keyId().compareTo(earlier.keyId());
        return byId > 0 || (byId == 0 && key.keyVersion() > earlier.keyVersion());
    }

    private static AuthorityRole role(String text) {
        for (AuthorityRole role : AuthorityRole.values()) {
            if (role.name().equals(text)) {
                return role;
            }
        }
        throw TrustRules.refused("A role is TECHNICAL or FINANCIAL");
    }

    private static int number(String text) {
        if (!NUMBER.matcher(text).matches()) {
            throw TrustRules.refused("A version is a positive number without leading zeros");
        }
        return Integer.parseInt(text);
    }

    /** The standard Base64 form of a key that the document writes as unpadded base64url. */
    private static String publicKey(String text) {
        byte[] der;
        try {
            der = Base64.getUrlDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw TrustRules.refused("A public key is unpadded base64url");
        }
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(der).equals(text)) {
            throw TrustRules.refused("A public key is unpadded base64url");
        }
        return Base64.getEncoder().encodeToString(der);
    }

    /** UTC to the second, which the registry also stores without loss. */
    private static Instant time(String text) {
        if (!TIME.matcher(text).matches()) {
            throw badTime();
        }
        Instant time;
        try {
            time = Instant.parse(text);
        } catch (DateTimeException e) {
            throw badTime();
        }
        // Such as 24:00:00, which is read as another day.
        if (!time.toString().equals(text)) {
            throw badTime();
        }
        return time;
    }

    private static RuntimeException badTime() {
        return TrustRules.refused("A time is an RFC 3339 UTC time to the second");
    }
}
