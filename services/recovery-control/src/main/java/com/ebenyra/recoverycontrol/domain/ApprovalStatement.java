package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * An {@code ebenyra-recovery-approval/1} statement: one authority's consent to one action on one
 * incident, bound to everything it was decided on. Reading it says nothing about who signed it.
 *
 * @param statement the statement, whose bytes are exactly those that the signature must cover
 * @param digest SHA-256 of those bytes
 */
public record ApprovalStatement(
        ControlIdentity identity,
        String action,
        UUID incident,
        RecoveryEpoch epoch,
        CheckpointSequence checkpoint,
        String checkpointDigest,
        String evidenceDigest,
        String controlHead,
        AuthorityRole role,
        String principalId,
        String subject,
        KeyReference key,
        int trustVersion,
        String nonce,
        Instant issuedAt,
        Instant expiresAt,
        CanonicalStatement statement,
        String digest) {

    public static final String TYPE = "ebenyra-recovery-approval/1";

    /** The only action that is built. Others that the design names are refused. */
    public static final String REOPEN = "REOPEN";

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
    private static final Pattern NONCE = Pattern.compile("[0-9a-f]{32}");

    public static ApprovalStatement parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) {
            throw refused("The approval is too large");
        }
        CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
        String incident = statement.value("incident");
        UUID id;
        try {
            id = UUID.fromString(incident);
        } catch (IllegalArgumentException e) {
            throw refused("The incident is not an identifier");
        }
        String nonce = statement.value("nonce");
        if (!id.toString().equals(incident) || !NONCE.matcher(nonce).matches()) {
            throw refused("The incident or the nonce is not well formed");
        }
        return new ApprovalStatement(
                new ControlIdentity(statement.value("environment"), statement.value("deployment")),
                statement.value("action"),
                id,
                new RecoveryEpoch(number(statement, "epoch")),
                new CheckpointSequence(number(statement, "checkpoint-sequence")),
                statement.value("checkpoint-digest"),
                statement.value("evidence-digest"),
                statement.value("control-head"),
                role(statement.value("role")),
                statement.value("principal"),
                statement.value("subject"),
                new KeyReference(statement.value("key-id"), Math.toIntExact(number(statement, "key-version"))),
                Math.toIntExact(number(statement, "trust-version")),
                nonce,
                time(statement, "issued-at"),
                time(statement, "expires-at"),
                statement,
                Digests.sha256Hex(bytes));
    }

    private static long number(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NUMBER.matcher(value).matches()) {
            throw refused("A number has no sign and no leading zero");
        }
        return Long.parseLong(value);
    }

    private static Instant time(CanonicalStatement statement, String name) {
        return StatementTimes.parse(statement.value(name))
                .orElseThrow(() -> refused("A time is an RFC 3339 UTC time to the second"));
    }

    private static AuthorityRole role(String text) {
        for (AuthorityRole role : AuthorityRole.values()) {
            if (role.name().equals(text)) {
                return role;
            }
        }
        throw refused("A role is TECHNICAL or FINANCIAL");
    }

    private static Problem refused(String why) {
        return new Problem(ErrorKind.FORBIDDEN, "RECOVERY_AUTHORIZATION_INVALID", why, false);
    }
}
