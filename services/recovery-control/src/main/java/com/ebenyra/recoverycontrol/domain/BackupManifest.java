package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * An {@code ebenyra-backup/2} or {@code ebenyra-backup/3} manifest: the recorded logical evidence of one coordinated
 * backup set. It holds no time, because compatibility is never judged by one.
 *
 * <p>The third format is the second plus {@code expectedScopes} (ADR-022, option 2). The format is not a field that a
 * writer chooses: a manifest that states scopes is a third one and one that states none is a second one, and each has
 * its own encoding. A second manifest therefore never states scopes, not even none: what scopes its set held is
 * unknown, and nothing here reads it as an empty list.
 *
 * <p>A manifest has one encoding, compact JSON with the keys in the order of {@link #canonical()}.
 * No value needs escaping. Its digest covers those exact bytes.
 */
public record BackupManifest(
        String environment,
        String deployment,
        String createdBy,
        List<String> dumpOrder,
        List<Database> databases,
        Consistency consistency,
        String verificationReportDigest,
        ExpectedScopes expectedScopes) {

    public static final String FORMAT = "ebenyra-backup/2";

    /** The format that states the scopes of the set. */
    public static final String FORMAT_V3 = "ebenyra-backup/3";

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._:+/-]{1,128}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VERSION = Pattern.compile("[1-9][0-9]{0,8}");

    /**
     * One dump of the set.
     *
     * @param flyway the schema version of the dumped database
     * @param gateEpoch the recovery epoch recorded in the dumped database
     * @param watermark a counter of the dumped database that only moves forward within an epoch
     */
    public record Database(
            String name,
            String file,
            String sha256,
            String flyway,
            long gateEpoch,
            String gatePhase,
            long watermark,
            String walLsnBefore,
            String walLsnAfter,
            String tableFingerprint) {

        public Database {
            requireToken(name);
            requireToken(file);
            requireDigest(sha256);
            if (flyway == null || !VERSION.matcher(flyway).matches()) {
                throw malformed();
            }
            requireCount(gateEpoch);
            requireToken(gatePhase);
            requireCount(watermark);
            requireToken(walLsnBefore);
            requireToken(walLsnAfter);
            requireDigest(tableFingerprint);
        }

        public int schemaVersion() {
            return Integer.parseInt(flyway);
        }

        private String canonical() {
            return "{\"name\":" + quoted(name)
                    + ",\"file\":" + quoted(file)
                    + ",\"sha256\":" + quoted(sha256)
                    + ",\"flyway\":" + quoted(flyway)
                    + ",\"gateEpoch\":" + gateEpoch
                    + ",\"gatePhase\":" + quoted(gatePhase)
                    + ",\"watermark\":" + watermark
                    + ",\"walLsnBefore\":" + quoted(walLsnBefore)
                    + ",\"walLsnAfter\":" + quoted(walLsnAfter)
                    + ",\"tableFingerprint\":" + quoted(tableFingerprint)
                    + "}";
        }
    }

    /**
     * What the offline comparison of the dumps found.
     *
     * @param rollForwardObligations steps that Transactions recorded without an effect at the owner
     */
    public record Consistency(
            String criterion, boolean ownerOperationsCovered, long rollForwardObligations, String obligationsDigest) {

        public Consistency {
            requireToken(criterion);
            requireCount(rollForwardObligations);
            requireDigest(obligationsDigest);
        }

        private String canonical() {
            return "{\"criterion\":" + quoted(criterion)
                    + ",\"ownerOperationsCovered\":" + ownerOperationsCovered
                    + ",\"rollForwardObligations\":" + rollForwardObligations
                    + ",\"obligationsDigest\":" + quoted(obligationsDigest)
                    + "}";
        }
    }

    /** A manifest of the second format: it states no scopes, so those of its set are unknown. */
    public BackupManifest(
            String environment,
            String deployment,
            String createdBy,
            List<String> dumpOrder,
            List<Database> databases,
            Consistency consistency,
            String verificationReportDigest) {
        this(environment, deployment, createdBy, dumpOrder, databases, consistency, verificationReportDigest, null);
    }

    public BackupManifest {
        requireToken(environment);
        requireToken(deployment);
        requireToken(createdBy);
        if (dumpOrder == null || databases == null || consistency == null) {
            throw malformed();
        }
        dumpOrder = List.copyOf(dumpOrder);
        dumpOrder.forEach(BackupManifest::requireToken);
        databases = List.copyOf(databases);
        requireDigest(verificationReportDigest);
    }

    /** The format of this manifest, which its scopes decide. */
    public String format() {
        return expectedScopes == null ? FORMAT : FORMAT_V3;
    }

    /** The scopes that the set holds; empty when the manifest is of the second format and states none. */
    public Optional<ExpectedScopes> expected() {
        return Optional.ofNullable(expectedScopes);
    }

    public String canonical() {
        return "{\"format\":" + quoted(format())
                + ",\"environment\":" + quoted(environment)
                + ",\"deployment\":" + quoted(deployment)
                + ",\"createdBy\":" + quoted(createdBy)
                + ",\"dumpOrder\":"
                + dumpOrder.stream().map(BackupManifest::quoted).collect(Collectors.joining(",", "[", "]"))
                + ",\"databases\":"
                + databases.stream().map(Database::canonical).collect(Collectors.joining(",", "[", "]"))
                + ",\"consistency\":" + consistency.canonical()
                + (expectedScopes == null ? "" : ",\"expectedScopes\":" + expectedScopes.canonical())
                + ",\"verificationReportDigest\":" + quoted(verificationReportDigest)
                + "}";
    }

    public String digest() {
        return Digests.sha256Hex(canonical());
    }

    /**
     * Refuses bytes that are not the one encoding of this manifest, so that an extra, missing,
     * repeated or reordered key cannot hide behind a reader that tolerates it.
     */
    public BackupManifest requireEncodedAs(byte[] bytes) {
        if (!Digests.sha256Hex(bytes).equals(digest())) {
            throw malformed();
        }
        return this;
    }

    public static Problem malformed() {
        return Problem.invalid(
                "MALFORMED_MANIFEST", "The backup manifest is not a canonical ebenyra-backup/2 or ebenyra-backup/3");
    }

    private static String quoted(String value) {
        return '"' + value + '"';
    }

    private static void requireToken(String value) {
        if (value == null || !TOKEN.matcher(value).matches()) {
            throw malformed();
        }
    }

    private static void requireDigest(String value) {
        if (value == null || !DIGEST.matcher(value).matches()) {
            throw malformed();
        }
    }

    private static void requireCount(long value) {
        if (value < 0) {
            throw malformed();
        }
    }
}
