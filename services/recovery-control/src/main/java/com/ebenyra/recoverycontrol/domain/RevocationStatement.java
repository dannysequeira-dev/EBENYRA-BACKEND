package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.common.recoverytrust.SignedStatements;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * An {@code ebenyra-recovery-revocation/1} statement. It can only remove trust, so the signature of
 * either configured root, or of the key itself, is enough. It takes effect when it is recorded,
 * whatever time it names.
 */
public record RevocationStatement(
        ControlIdentity identity,
        KeyReference key,
        Reason reason,
        Instant effectiveAt,
        String nonce,
        CanonicalStatement statement,
        String digest) {

    public static final String TYPE = "ebenyra-recovery-revocation/1";

    public enum Reason {
        ROTATED,
        COMPROMISED,
        PERSONNEL
    }

    private static final List<String> NAMES =
            List.of("environment", "deployment", "key-id", "key-version", "reason", "effective-at", "nonce");

    private static final int MAX_BYTES = 4096;
    private static final Pattern VERSION = Pattern.compile("[1-9][0-9]{0,8}");
    private static final Pattern NONCE = Pattern.compile("[0-9a-f]{32}");

    public static RevocationStatement parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw invalid("The revocation is too large");
        }
        CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
        String version = statement.value("key-version");
        String nonce = statement.value("nonce");
        if (!VERSION.matcher(version).matches() || !NONCE.matcher(nonce).matches()) {
            throw invalid("The key version or the nonce is not well formed");
        }
        Reason reason = null;
        for (Reason value : Reason.values()) {
            if (value.name().equals(statement.value("reason"))) {
                reason = value;
            }
        }
        if (reason == null) {
            throw invalid("A reason is ROTATED, COMPROMISED or PERSONNEL");
        }
        return new RevocationStatement(
                new ControlIdentity(statement.value("environment"), statement.value("deployment")),
                new KeyReference(statement.value("key-id"), Integer.parseInt(version)),
                reason,
                StatementTimes.parse(statement.value("effective-at"))
                        .orElseThrow(() -> invalid("A time is an RFC 3339 UTC time to the second")),
                nonce,
                statement,
                Digests.sha256Hex(bytes));
    }

    /** @param signers Base64 of the public keys that may revoke this key */
    public void requireSignedByOneOf(String signature, List<String> signers) {
        byte[] bytes = statement.bytes();
        if (signers.stream().noneMatch(signer -> SignedStatements.verifies(bytes, signature, signer))) {
            throw new Problem(
                    ErrorKind.FORBIDDEN,
                    "RECOVERY_AUTHORIZATION_INVALID",
                    "A configured root or the key itself must sign its revocation",
                    false);
        }
    }

    private static Problem invalid(String why) {
        return Problem.invalid("INVALID_REVOCATION", why);
    }
}
