package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Whether a backup set may become a checkpoint, judged from its recorded logical evidence against the
 * control head and the newest registered set. No time is read.
 */
public final class CheckpointRules {

    /** The consistency criterion: owners are dumped before Transactions. */
    public static final String CRITERION = "owners-before-transactions";

    private static final String OPEN_GATE = "OPEN";

    private CheckpointRules() {}

    /**
     * @param newest the newest registered set, if any; it constrains only a set of its own epoch,
     *     because a restore legitimately moves the counters of a database back
     */
    public static void requireRegistrable(BackupManifest manifest, ControlHead head, Optional<BackupManifest> newest) {
        requireInScope(manifest, head.identity());
        requireCompleteAndConsistent(manifest);
        if (head.phase() != RecoveryPhase.OPEN) {
            throw Problem.conflict("CHECKPOINT_NOT_ELIGIBLE", "A set is registered only while the environment is open");
        }
        for (BackupManifest.Database database : manifest.databases()) {
            if (database.gateEpoch() != head.epoch().value()) {
                throw stale("A database of the set records another recovery epoch");
            }
        }
        newest.ifPresent(previous -> requireNotBehind(manifest, previous));
    }

    private static void requireInScope(BackupManifest manifest, ControlIdentity served) {
        if (!new ControlIdentity(manifest.environment(), manifest.deployment()).equals(served)) {
            throw Problem.invalid("CHECKPOINT_OUT_OF_SCOPE", "The set is of another environment or deployment");
        }
    }

    private static void requireCompleteAndConsistent(BackupManifest manifest) {
        List<String> order =
                Arrays.stream(Participant.values()).map(Participant::code).toList();
        List<String> listed =
                manifest.databases().stream().map(BackupManifest.Database::name).toList();
        if (!listed.equals(order) || !manifest.dumpOrder().equals(order)) {
            throw incompatible("A set holds each database once, dumped owners before Transactions");
        }
        if (!manifest.databases().stream().allMatch(database -> OPEN_GATE.equals(database.gatePhase()))) {
            throw incompatible("Every database of a set is dumped while its gate is open");
        }
        BackupManifest.Consistency consistency = manifest.consistency();
        if (!CRITERION.equals(consistency.criterion()) || !consistency.ownerOperationsCovered()) {
            throw incompatible("Transactions must know every operation that an owner dump names");
        }
    }

    private static void requireNotBehind(BackupManifest manifest, BackupManifest previous) {
        for (BackupManifest.Database database : manifest.databases()) {
            for (BackupManifest.Database earlier : previous.databases()) {
                boolean sameDatabaseAndEpoch =
                        earlier.name().equals(database.name()) && earlier.gateEpoch() == database.gateEpoch();
                if (sameDatabaseAndEpoch
                        && (database.watermark() < earlier.watermark()
                                || database.schemaVersion() < earlier.schemaVersion())) {
                    throw stale("A database of the set is behind the newest registered set");
                }
            }
        }
    }

    private static Problem stale(String reason) {
        return Problem.conflict("CHECKPOINT_STALE", reason);
    }

    private static Problem incompatible(String reason) {
        return Problem.conflict("CHECKPOINT_INCOMPATIBLE", reason);
    }
}
