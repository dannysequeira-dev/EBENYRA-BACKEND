package com.ebenyra.recoverycontrol;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import com.ebenyra.recoverycontrol.domain.CheckpointRules;
import com.ebenyra.recoverycontrol.domain.ExpectedScopes;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.function.UnaryOperator;

/** Synthetic backup manifests. No dump exists behind them. */
final class ManifestFixtures {

    static final List<String> ORDER =
            Arrays.stream(Participant.values()).map(Participant::code).toList();

    private ManifestFixtures() {}

    /**
     * A consistent set of one epoch.
     *
     * @param watermark the counter of every database; a later set has a higher one
     */
    static BackupManifest manifest(long epoch, long watermark) {
        return new BackupManifest(
                TrustFixtures.ENVIRONMENT,
                TrustFixtures.DEPLOYMENT,
                "synthetic-backup-job",
                ORDER,
                ORDER.stream().map(name -> database(name, epoch, watermark)).toList(),
                new BackupManifest.Consistency(CheckpointRules.CRITERION, true, 0, Digests.sha256Hex("no obligations")),
                Digests.sha256Hex("report " + epoch + " " + watermark));
    }

    /** A consistent set of the third format that states these scopes (any order, without duplicates). */
    static BackupManifest manifest(long epoch, long watermark, String... scopes) {
        BackupManifest base = manifest(epoch, watermark);
        return new BackupManifest(
                base.environment(),
                base.deployment(),
                base.createdBy(),
                base.dumpOrder(),
                base.databases(),
                base.consistency(),
                base.verificationReportDigest(),
                expected(scopes));
    }

    /** Each scope in every source, which is one way to hold them, and the union that follows. */
    static ExpectedScopes expected(String... scopes) {
        List<String> sorted = Arrays.stream(scopes).sorted().toList();
        String digest = ExpectedScopes.digestOf(sorted);
        return new ExpectedScopes(
                ExpectedScopes.DERIVATION,
                ExpectedScopes.SOURCES.stream()
                        .map(name -> new ExpectedScopes.Source(name, sorted.size(), digest))
                        .toList(),
                sorted,
                digest);
    }

    static BackupManifest.Database database(String name, long epoch, long watermark) {
        return new BackupManifest.Database(
                name,
                name + "-" + watermark + ".dump",
                Digests.sha256Hex(name + watermark),
                "3",
                epoch,
                "OPEN",
                watermark,
                "0/1000",
                "0/2000",
                Digests.sha256Hex("tables " + name + watermark));
    }

    static BackupManifest withDatabases(BackupManifest manifest, List<BackupManifest.Database> databases) {
        return new BackupManifest(
                manifest.environment(),
                manifest.deployment(),
                manifest.createdBy(),
                manifest.dumpOrder(),
                databases,
                manifest.consistency(),
                manifest.verificationReportDigest(),
                manifest.expectedScopes());
    }

    /** The same set with one database rewritten. */
    static BackupManifest changing(
            BackupManifest manifest, String name, UnaryOperator<BackupManifest.Database> change) {
        return withDatabases(
                manifest,
                manifest.databases().stream()
                        .map(database -> database.name().equals(name) ? change.apply(database) : database)
                        .toList());
    }

    static BackupManifest.Database with(
            BackupManifest.Database database, String flyway, long gateEpoch, String gatePhase, long watermark) {
        return new BackupManifest.Database(
                database.name(),
                database.file(),
                database.sha256(),
                flyway,
                gateEpoch,
                gatePhase,
                watermark,
                database.walLsnBefore(),
                database.walLsnAfter(),
                database.tableFingerprint());
    }

    static BackupManifest scoped(BackupManifest manifest, String environment, String deployment) {
        return new BackupManifest(
                environment,
                deployment,
                manifest.createdBy(),
                manifest.dumpOrder(),
                manifest.databases(),
                manifest.consistency(),
                manifest.verificationReportDigest(),
                manifest.expectedScopes());
    }

    static BackupManifest consistency(BackupManifest manifest, String criterion, boolean covered) {
        return new BackupManifest(
                manifest.environment(),
                manifest.deployment(),
                manifest.createdBy(),
                manifest.dumpOrder(),
                manifest.databases(),
                new BackupManifest.Consistency(
                        criterion, covered, 0, manifest.consistency().obligationsDigest()),
                manifest.verificationReportDigest(),
                manifest.expectedScopes());
    }

    static BackupManifest dumpOrder(BackupManifest manifest, List<String> order) {
        return new BackupManifest(
                manifest.environment(),
                manifest.deployment(),
                manifest.createdBy(),
                order,
                manifest.databases(),
                manifest.consistency(),
                manifest.verificationReportDigest(),
                manifest.expectedScopes());
    }

    static String encoded(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
