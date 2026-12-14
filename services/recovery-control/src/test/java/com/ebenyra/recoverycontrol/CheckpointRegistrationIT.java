package com.ebenyra.recoverycontrol;

import static com.ebenyra.recoverycontrol.ManifestFixtures.changing;
import static com.ebenyra.recoverycontrol.ManifestFixtures.consistency;
import static com.ebenyra.recoverycontrol.ManifestFixtures.manifest;
import static com.ebenyra.recoverycontrol.ManifestFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.application.CheckpointRegistrationService;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Registration of backup sets over HTTP and its database. Every test has a database of its own. */
class CheckpointRegistrationIT {

    private static final String REGISTRATIONS = "/checkpoints/registrations";

    private ControlHarness control;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_checkpoints");
        control.registerTrust();
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private ControlHarness.Answer register(BackupManifest manifest) {
        return registerText(manifest.canonical());
    }

    private ControlHarness.Answer registerText(String text) {
        return control.post(
                ControlCluster.BACKUP_REGISTRAR, REGISTRATIONS, Map.of("manifest", ManifestFixtures.encoded(text)));
    }

    private ControlHarness.Answer verify(String token, BackupManifest manifest, String report, String outcome) {
        return control.post(
                token,
                REGISTRATIONS + "/" + manifest.digest() + "/verification",
                Map.of("verificationReportDigest", report, "outcome", outcome));
    }

    private ControlHarness.Answer verify(BackupManifest manifest) {
        return verify(ControlCluster.BACKUP_VERIFIER, manifest, manifest.verificationReportDigest(), "VERIFIED");
    }

    private ControlHarness.Answer registerAndVerify(BackupManifest manifest) {
        register(manifest).ok();
        return verify(manifest).ok();
    }

    /** Epoch, latest checkpoint, registrations by state and checkpoint log entries. */
    private List<String> state() {
        return control.rows("""
                SELECT concat('epoch ', epoch, ' latest ', latest_checkpoint_seq) FROM control_head
                UNION ALL SELECT concat(state, ' ', coalesce(checkpoint_seq::text, '-'), ' ', manifest_digest)
                    FROM backup_registration
                UNION ALL SELECT concat(kind, ' ', count(*)) FROM control_log WHERE kind LIKE 'CHECKPOINT%'
                    GROUP BY kind
                ORDER BY 1""");
    }

    private String epochAndLatest() {
        return control.value("SELECT concat(epoch, ' ', latest_checkpoint_seq) FROM control_head");
    }

    @Test
    void registrationIsIdempotent() {
        control.openBySql();
        BackupManifest set = manifest(1, 10);

        ControlHarness.Answer pending = register(set).ok();
        assertThat(pending.text("state")).isEqualTo("PENDING");
        assertThat(pending.text("manifestDigest")).isEqualTo(set.digest());
        assertThat(pending.body().get("checkpointSequence").isNull()).isTrue();
        List<String> afterPending = state();
        assertThat(register(set).ok().body()).isEqualTo(pending.body());
        assertThat(state()).isEqualTo(afterPending);
        assertThat(epochAndLatest()).isEqualTo("1 0");

        ControlHarness.Answer registered = verify(set).ok();
        assertThat(registered.number("checkpointSequence")).isEqualTo(1);
        List<String> afterVerification = state();
        assertThat(verify(set).ok().body()).isEqualTo(registered.body());
        assertThat(register(set).ok().body()).isEqualTo(registered.body());
        assertThat(state()).isEqualTo(afterVerification);
        verify(ControlCluster.BACKUP_VERIFIER, set, set.verificationReportDigest(), "FAILED")
                .refused(409, "CHECKPOINT_DECIDED");
        // A restore tool reads the registered set at a sequence and compares its own manifest with it.
        ControlHarness.Answer read = control.get(
                        ControlCluster.RECOVERY_OPERATOR, "/checkpoints/registrations/by-sequence/1")
                .ok();
        assertThat(read.text("manifestDigest")).isEqualTo(set.digest());
        control.get(ControlCluster.RECOVERY_OPERATOR, "/checkpoints/registrations/by-sequence/9")
                .refused(404, "NOT_FOUND");

        // The same files under other evidence are another set, with a number of its own.
        BackupManifest other = changing(set, "wallet", database -> with(database, "3", 1, "OPEN", 11));
        assertThat(registerAndVerify(other).number("checkpointSequence")).isEqualTo(2);
        assertThat(epochAndLatest()).isEqualTo("1 2");
    }

    @Test
    void concurrentRegistrationsGetConsecutiveSequences() {
        control.openBySql();
        List<BackupManifest> sets = List.of(manifest(1, 10), manifest(1, 10), manifest(1, 10));
        List<ControlHarness.Answer> same =
                sets.stream().map(set -> CompletableFuture.supplyAsync(() -> register(set))).toList().stream()
                        .map(CompletableFuture::join)
                        .toList();
        same.forEach(ControlHarness.Answer::ok);
        assertThat(control.value("SELECT count(*) FROM backup_registration")).isEqualTo("1");

        List<CompletableFuture<ControlHarness.Answer>> verifications = List.of(
                CompletableFuture.supplyAsync(() -> verify(sets.getFirst())),
                CompletableFuture.supplyAsync(() -> verify(sets.getFirst())));
        assertThat(verifications.stream().map(attempt -> attempt.join().ok().number("checkpointSequence")))
                .containsExactly(1L, 1L);
        assertThat(epochAndLatest()).isEqualTo("1 1");
    }

    @Test
    void crashBetweenPendingAndVerifyConsumesNoSequence() {
        control.openBySql();
        BackupManifest abandoned = manifest(1, 10);
        register(abandoned).ok();
        control.restart();
        assertThat(epochAndLatest()).isEqualTo("1 0");

        // A verification that fails while committing, after it chose a number.
        BackupManifest set = manifest(1, 11);
        register(set).ok();
        control.execute(
                "control_owner",
                "CREATE FUNCTION it_fail_head() RETURNS trigger LANGUAGE plpgsql AS"
                        + " 'BEGIN RAISE EXCEPTION ''injected failure''; END'",
                "CREATE TRIGGER it_fail_head BEFORE UPDATE ON control_head FOR EACH ROW EXECUTE FUNCTION"
                        + " it_fail_head()");
        List<String> before = state();
        assertThat(verify(set).status()).isEqualTo(500);
        assertThat(state()).isEqualTo(before);
        control.execute("control_owner", "DROP TRIGGER it_fail_head ON control_head", "DROP FUNCTION it_fail_head()");
        control.restart();

        assertThat(verify(set).ok().number("checkpointSequence")).isEqualTo(1);
        assertThat(control.value(
                        "SELECT state FROM backup_registration WHERE manifest_digest = '" + abandoned.digest() + "'"))
                .isEqualTo("PENDING");
        // The abandoned set is now behind the registered one.
        verify(abandoned).refused(409, "CHECKPOINT_STALE");
        assertThat(epochAndLatest()).isEqualTo("1 1");
    }

    @Test
    void sameCredentialCannotVerify() {
        control.openBySql();
        BackupManifest set = manifest(1, 10);
        register(set).ok();

        verify(ControlCluster.BACKUP_REGISTRAR, set, set.verificationReportDigest(), "VERIFIED")
                .refused(403, "FORBIDDEN");
        control.post(
                        ControlCluster.BACKUP_VERIFIER,
                        REGISTRATIONS,
                        Map.of("manifest", ManifestFixtures.encoded(set.canonical())))
                .refused(403, "FORBIDDEN");
        // Even if permissions were granted wrongly, the use case and the database refuse the actor.
        assertThatThrownBy(() -> control.bean(CheckpointRegistrationService.class)
                        .verify(set.digest(), set.verificationReportDigest(), true, "backup-registrar"))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("SEPARATION_REQUIRED"));
        verify(ControlCluster.BACKUP_VERIFIER, set, Digests.sha256Hex("another report"), "VERIFIED")
                .refused(409, "VERIFICATION_MISMATCH");
        assertThat(epochAndLatest()).isEqualTo("1 0");

        // One credential with both permissions stops the start.
        assertThatThrownBy(() -> ControlCluster.start(
                                RecoveryControlApplication.builder(),
                                ControlCluster.fresh("db_it_checkpoint_separation"),
                                "sandbox",
                                "",
                                "",
                                "--ebenyra.auth.callers.backup-registrar.permissions="
                                        + "recovery-control:backup-register,recovery-control:backup-verify")
                        .close())
                .hasStackTraceContaining("must not hold both");
    }

    @Test
    void aSetThatFailsVerificationIsRejectedForGood() {
        control.openBySql();
        BackupManifest set = manifest(1, 10);
        register(set).ok();

        assertThat(verify(ControlCluster.BACKUP_VERIFIER, set, set.verificationReportDigest(), "FAILED")
                        .ok()
                        .text("state"))
                .isEqualTo("REJECTED");
        verify(set).refused(409, "CHECKPOINT_DECIDED");
        assertThat(register(set).ok().text("state")).isEqualTo("REJECTED");
        assertThat(epochAndLatest()).isEqualTo("1 0");
    }

    @Test
    void routineBackupDoesNotAdvanceEpoch() {
        control.openBySql();
        String incidents = control.value("SELECT count(*) FROM recovery_incident");
        for (int watermark = 1; watermark <= 3; watermark++) {
            assertThat(registerAndVerify(manifest(1, watermark)).number("checkpointSequence"))
                    .isEqualTo(watermark);
            assertThat(epochAndLatest()).isEqualTo("1 " + watermark);
        }
        assertThat(control.value("SELECT concat(phase, ' ', intake) FROM control_head"))
                .isEqualTo("OPEN f");
        assertThat(control.value("SELECT count(*) FROM recovery_incident")).isEqualTo(incidents);
    }

    @Test
    void wrongEnvironmentManifestRefused() {
        control.openBySql();
        List<String> before = state();

        register(ManifestFixtures.scoped(manifest(1, 10), "production", TrustFixtures.DEPLOYMENT))
                .refused(400, "CHECKPOINT_OUT_OF_SCOPE");
        register(ManifestFixtures.scoped(manifest(1, 10), TrustFixtures.ENVIRONMENT, "elsewhere"))
                .refused(400, "CHECKPOINT_OUT_OF_SCOPE");

        assertThat(state()).isEqualTo(before);
    }

    @Test
    void inconsistentSetRefused() {
        control.openBySql();
        BackupManifest good = manifest(1, 10);
        List<String> before = state();

        for (BackupManifest incompatible : List.of(
                consistency(good, good.consistency().criterion(), false),
                consistency(good, "timestamps", true),
                ManifestFixtures.withDatabases(good, good.databases().subList(0, 3)),
                ManifestFixtures.withDatabases(
                        good,
                        List.of(
                                good.databases().get(0),
                                good.databases().get(1),
                                good.databases().get(2),
                                good.databases().get(2))),
                ManifestFixtures.dumpOrder(good, List.of("transactions", "ledger", "wallet", "reconciliation")),
                changing(good, "ledger", database -> with(database, "3", 1, "FENCED", 10)))) {
            register(incompatible).refused(409, "CHECKPOINT_INCOMPATIBLE");
        }
        // One database of another recovery epoch, older or newer.
        for (long epoch : List.of(0L, 2L)) {
            register(changing(good, "wallet", database -> with(database, "3", epoch, "OPEN", 10)))
                    .refused(409, "CHECKPOINT_STALE");
        }
        for (String text : List.of(
                good.canonical() + "\n",
                good.canonical().replace("{\"format\"", "{ \"format\""),
                good.canonical().replace("\"createdBy\"", "\"takenAt\":\"2026-01-01T00:00:00Z\",\"createdBy\""),
                good.canonical().replace("ebenyra-backup/2", "ebenyra-backup/1"),
                good.canonical().replace("\"watermark\":10", "\"watermark\":\"10\""),
                "{}",
                "not json")) {
            registerText(text).refused(400, "MALFORMED_MANIFEST");
        }
        assertThat(state()).isEqualTo(before);
    }

    @Test
    void aSetBehindTheRegisteredOnesIsStaleByItsRecordedEvidence() {
        control.openBySql();
        registerAndVerify(manifest(1, 10));
        List<String> before = state();

        // One counter or one schema version behind is enough, however new the files are.
        register(changing(manifest(1, 20), "ledger", database -> with(database, "3", 1, "OPEN", 9)))
                .refused(409, "CHECKPOINT_STALE");
        register(changing(manifest(1, 20), "wallet", database -> with(database, "2", 1, "OPEN", 20)))
                .refused(409, "CHECKPOINT_STALE");
        assertThat(state()).isEqualTo(before);

        // Pending sets may be verified in any order, but never behind a registered one.
        BackupManifest first = manifest(1, 20);
        BackupManifest second = manifest(1, 30);
        register(first).ok();
        register(second).ok();
        verify(second).ok();
        verify(first).refused(409, "CHECKPOINT_STALE");
        assertThat(epochAndLatest()).isEqualTo("1 2");
    }

    @Test
    void aSetIsRegisteredOnlyWhileTheEnvironmentIsOpen() {
        // Before the first recovery epoch nothing is open.
        register(manifest(0, 1)).refused(409, "CHECKPOINT_NOT_ELIGIBLE");

        control.openBySql();
        BackupManifest pending = manifest(1, 10);
        register(pending).ok();
        control.fenceBySql();

        verify(pending).refused(409, "CHECKPOINT_NOT_ELIGIBLE");
        register(manifest(2, 11)).refused(409, "CHECKPOINT_NOT_ELIGIBLE");
        assertThat(epochAndLatest()).isEqualTo("2 0");
    }

    @Test
    void olderCheckpointRestorableLatestPreserved() {
        control.openBySql();
        BackupManifest older = manifest(1, 10);
        registerAndVerify(older);
        registerAndVerify(manifest(1, 20));

        // The older set stays registered under its number, and the latest never goes back.
        assertThat(register(older).ok().number("checkpointSequence")).isEqualTo(1);
        assertThat(epochAndLatest()).isEqualTo("1 2");
        assertThatThrownBy(() -> control.moveHead("latest_checkpoint_seq = 1"))
                .hasStackTraceContaining("never decreases");

        // A later epoch starts its own comparison, because a restore moves counters back.
        control.openBySql();
        assertThat(registerAndVerify(manifest(2, 1)).number("checkpointSequence"))
                .isEqualTo(3);
        register(manifest(1, 30)).refused(409, "CHECKPOINT_STALE");
        assertThat(epochAndLatest()).isEqualTo("2 3");

        // An incident may restore the older set. The newest number stays, and only the epoch moved.
        RecoveryDriver driver = new RecoveryDriver(control);
        driver.initiate();
        driver.fence();
        ControlHarness.Answer declared = driver.declare(1, "wallet").ok();
        assertThat(declared.number("checkpointSequence")).isEqualTo(1);
        assertThat(declared.text("phase")).isEqualTo("RESTORING");
        assertThat(epochAndLatest()).isEqualTo("3 3");
        assertThat(driver.leased("wallet", 3, "FENCED").checkpointSequence()).isEqualTo(1);
        assertThat(register(older).ok().number("checkpointSequence")).isEqualTo(1);
    }
}
