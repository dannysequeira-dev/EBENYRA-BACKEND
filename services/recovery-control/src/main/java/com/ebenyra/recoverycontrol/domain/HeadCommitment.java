package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What the control plane commits to an independent anchor (ADR-023): the position and digest of its own hash-chained
 * control log, the epoch, the phase and the trust version at that position, and the digest of the commitment before it.
 * The anchor holds a chain of them. A control plane whose log is behind the newest commitment, or whose log has another
 * digest at the committed position, was restored or forked, and says so.
 *
 * <p>The anchor sequence is the position in the anchor's own chain, so that two writers cannot both append number
 * {@code n}. The statement is signed with an anchor key that is not the state key: whoever holds the state key can
 * sign a lease, and that is no reason to let it write the memory that detects a rollback.
 */
public record HeadCommitment(
        String environment,
        String deployment,
        long anchorSequence,
        long logSequence,
        String logDigest,
        long epoch,
        String phase,
        long trustVersion,
        String previous,
        Instant issuedAt) {

    public static final String TYPE = "ebenyra-recovery-anchor/1";

    /** The digest that the first commitment names as its predecessor. */
    public static final String GENESIS = "0".repeat(64);

    private static final List<String> NAMES = List.of(
            "environment",
            "deployment",
            "anchor-sequence",
            "log-sequence",
            "log-digest",
            "epoch",
            "phase",
            "trust-version",
            "previous",
            "issued-at");

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,17}");
    private static final Pattern PHASE = Pattern.compile("[A-Z_]{1,32}");

    public HeadCommitment {
        if (anchorSequence < 1 || logSequence < 1 || epoch < 0 || trustVersion < 0) {
            throw refused("A commitment has positive positions");
        }
        if (!DIGEST.matcher(logDigest).matches() || !DIGEST.matcher(previous).matches()) {
            throw refused("A digest is 64 lowercase hexadecimal characters");
        }
        if (!PHASE.matcher(phase).matches()) {
            throw refused("A phase is a name in capitals");
        }
        issuedAt = issuedAt.truncatedTo(ChronoUnit.SECONDS);
    }

    public byte[] bytes() {
        return new CanonicalStatement(
                        TYPE,
                        List.of(
                                field("environment", environment),
                                field("deployment", deployment),
                                field("anchor-sequence", Long.toString(anchorSequence)),
                                field("log-sequence", Long.toString(logSequence)),
                                field("log-digest", logDigest),
                                field("epoch", Long.toString(epoch)),
                                field("phase", phase),
                                field("trust-version", Long.toString(trustVersion)),
                                field("previous", previous),
                                field("issued-at", issuedAt.toString())))
                .bytes();
    }

    /** SHA-256 of the exact bytes: what the next commitment names as its predecessor. */
    public String digest() {
        return Digests.sha256Hex(bytes());
    }

    public static HeadCommitment parse(byte[] bytes) {
        CanonicalStatement statement = CanonicalStatement.parse(bytes, TYPE, NAMES);
        HeadCommitment commitment = new HeadCommitment(
                statement.value("environment"),
                statement.value("deployment"),
                number(statement, "anchor-sequence"),
                number(statement, "log-sequence"),
                statement.value("log-digest"),
                number(statement, "epoch"),
                statement.value("phase"),
                number(statement, "trust-version"),
                statement.value("previous"),
                time(statement.value("issued-at")));
        if (!java.util.Arrays.equals(commitment.bytes(), bytes)) {
            throw refused("The commitment is not in its canonical form");
        }
        return commitment;
    }

    private static Instant time(String value) {
        try {
            return Instant.parse(value);
        } catch (java.time.format.DateTimeParseException unreadable) {
            throw refused("A time is an RFC 3339 UTC time to the second");
        }
    }

    private static CanonicalStatement.Field field(String name, String value) {
        return new CanonicalStatement.Field(name, value);
    }

    private static long number(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NUMBER.matcher(value).matches()) {
            throw refused("A number has no sign and no leading zero");
        }
        return Long.parseLong(value);
    }

    private static Problem refused(String why) {
        return Problem.invalid("MALFORMED_COMMITMENT", why);
    }
}
