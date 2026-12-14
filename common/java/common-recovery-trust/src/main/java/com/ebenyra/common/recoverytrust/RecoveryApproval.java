package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.identity.Digests;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * An {@code ebenyra-recovery-approval/1} statement as a service reads it: one authority's consent to
 * reopen one incident. Reading it says nothing about who signed it.
 *
 * @param digest SHA-256 of the exact bytes
 */
public record RecoveryApproval(
        String environment,
        String deployment,
        String action,
        String incident,
        long epoch,
        long checkpointSequence,
        String checkpointDigest,
        String evidenceDigest,
        String controlHead,
        String role,
        String principal,
        String subject,
        String keyId,
        long keyVersion,
        long trustVersion,
        String nonce,
        Instant issuedAt,
        Instant expiresAt,
        String digest) {

    public static final String TYPE = "ebenyra-recovery-approval/1";

    private static final List<String> NAMES = List.of(
            "environment",
            "deployment",
            "action",
            "incident",
            "epoch",
            "checkpoint-sequence",
            "checkpoint-digest",
            "evidence-digest",
            "control-head",
            "role",
            "principal",
            "subject",
            "key-id",
            "key-version",
            "trust-version",
            "nonce",
            "issued-at",
            "expires-at");

    private static final int MAX_BYTES = 8192;
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");

    public static RecoveryApproval parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw ReopeningVerifier.refused("The approval is too large");
        }
        CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
        String incident = statement.value("incident");
        try {
            if (!UUID.fromString(incident).toString().equals(incident)) {
                throw ReopeningVerifier.refused("The incident is not an identifier");
            }
        } catch (IllegalArgumentException e) {
            throw ReopeningVerifier.refused("The incident is not an identifier");
        }
        return new RecoveryApproval(
                statement.value("environment"),
                statement.value("deployment"),
                statement.value("action"),
                incident,
                number(statement, "epoch"),
                number(statement, "checkpoint-sequence"),
                statement.value("checkpoint-digest"),
                statement.value("evidence-digest"),
                statement.value("control-head"),
                statement.value("role"),
                statement.value("principal"),
                statement.value("subject"),
                statement.value("key-id"),
                number(statement, "key-version"),
                number(statement, "trust-version"),
                statement.value("nonce"),
                time(statement, "issued-at"),
                time(statement, "expires-at"),
                Digests.sha256Hex(bytes));
    }

    private static long number(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NUMBER.matcher(value).matches()) {
            throw ReopeningVerifier.refused("A number has no sign and no leading zero");
        }
        return Long.parseLong(value);
    }

    private static Instant time(CanonicalStatement statement, String name) {
        return StatementTimes.parse(statement.value(name))
                .orElseThrow(() -> ReopeningVerifier.refused("A time is an RFC 3339 UTC time to the second"));
    }
}
