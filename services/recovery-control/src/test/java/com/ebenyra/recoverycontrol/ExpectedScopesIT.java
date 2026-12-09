package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.recoverycontrol.domain.BackupManifest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The expected scopes of an {@code ebenyra-backup/3} manifest (ADR-022, option 2) against the real control plane and
 * database. The manifests are synthetic: nothing here shows that a backup procedure derived their scopes. That is shown
 * by the backup job and the independent verifier, in {@code FullRecoveryScenarioIT} and the sandbox drill.
 */
class ExpectedScopesIT {

    private static final String A = EvidenceFixtures.SCOPE_A;
    private static final String B = EvidenceFixtures.SCOPE_B;
    private static final String C = "33333333-3333-4333-8333-333333333333.cccccccc-cccc-4ccc-8ccc-cccccccccccc";

    private ControlHarness control;
    private RecoveryDriver driver;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_expected_scopes");
        control.registerTrust();
        control.openBySql();
        driver = new RecoveryDriver(control);
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private ControlHarness.Answer register(BackupManifest set) {
        return control.post(
                ControlCluster.BACKUP_REGISTRAR,
                "/checkpoints/registrations",
                Map.of("manifest", ManifestFixtures.encoded(set.canonical())));
    }

    private long registered(BackupManifest set) {
        register(set).ok();
        return control.post(
                        ControlCluster.BACKUP_VERIFIER,
                        "/checkpoints/registrations/" + set.digest() + "/verification",
                        Map.of("verificationReportDigest", set.verificationReportDigest(), "outcome", "VERIFIED"))
                .ok()
                .number("checkpointSequence");
    }

    private ControlHarness.Answer run(String scope, String runId, long checkpoint) {
        return driver.run(scope, runId, checkpoint, "PASSED");
    }

    @Test
    void aThirdManifestIsRegisteredAndVerifiedAndASecondOneStillIs() {
        BackupManifest third = ManifestFixtures.manifest(1, 10, A, B);
        BackupManifest second = ManifestFixtures.manifest(1, 11);
        assertThat(registered(third)).isEqualTo(1);
        assertThat(registered(second)).isEqualTo(2);
        // The stored bytes are the registered ones, and a registration read back is the same manifest, scopes and all.
        assertThat(control.value("SELECT position(convert_to('\"format\":\"ebenyra-backup/3\"', 'UTF8') IN manifest)"
                        + " FROM backup_registration WHERE checkpoint_seq = 1"))
                .isEqualTo("2");
        assertThat(control.value("SELECT position(convert_to('expectedScopes', 'UTF8') IN manifest)"
                        + " FROM backup_registration WHERE checkpoint_seq = 2"))
                .isEqualTo("0");
    }

    @Test
    void aTamperedThirdManifestIsRefusedAtRegistrationAndNothingIsKept() {
        BackupManifest third = ManifestFixtures.manifest(1, 10, A, B);
        String text = third.canonical();
        for (String tampered : List.of(
                // A scope changed, one removed, one added, or the digest of the list changed.
                text.replace(A, C),
                text.replace("\"" + A + "\",", ""),
                text.replace("\"scopes\":[", "\"scopes\":[\"" + C + "\","),
                text.replace(third.expected().orElseThrow().digest(), "0".repeat(64)),
                // A third manifest that states no scopes, and a second one that states some.
                text.replaceFirst(
                        ",\"expectedScopes\":.*,\"verificationReportDigest\"", ",\"verificationReportDigest\""),
                text.replace("ebenyra-backup/3", "ebenyra-backup/2"))) {
            control.post(
                            ControlCluster.BACKUP_REGISTRAR,
                            "/checkpoints/registrations",
                            Map.of("manifest", ManifestFixtures.encoded(tampered)))
                    .refused(400, "MALFORMED_MANIFEST");
        }
        assertThat(control.value("SELECT count(*) FROM backup_registration")).isEqualTo("0");
    }

    @Test
    void everyScopeThatTheManifestStatesNeedsARunAndTheCoverageSaysSo() {
        registered(ManifestFixtures.manifest(1, 10, A, B));
        driver.toReconciling(1, "ledger", "wallet", "transactions");
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeCoverage")).isEqualTo("VERIFIED_FROM_MANIFEST");
        assertThat(view.text("scopeBasis")).isEqualTo("MANIFEST");
        assertThat(view.body().get("expectedScopes").toString()).isEqualTo("[\"" + A + "\",\"" + B + "\"]");
        assertThat(view.body().get("scopes").size()).isZero();

        // Partial recovery: one of two scopes was run, and nobody listed the other.
        run(A, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");
        // A scope that the manifest does not state is refused, with its ticket and with a statement that holds one.
        driver.ticket(C).refused(409, "SCOPE_UNEXPECTED");
        driver.reconciliation(driver.evidence().run(1, C, "run-1", 1, "PASSED")).refused(409, "SCOPE_UNEXPECTED");
        run(B, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();

        String document = driver.binding().ok().text("evidenceDocument");
        assertThat(document)
                .contains("\nexpected-scopes=" + A + "," + B
                        + "\ncoverage=VERIFIED_FROM_MANIFEST\ncontrol-head-at-freeze=")
                .doesNotContain("\nscopes=");
        driver.approveBoth();
        driver.reopen().ok();
        assertThat(driver.phase()).isEqualTo("OPEN");
    }

    @Test
    void aDeclarationAddsToTheManifestAndCannotRemoveFromIt() {
        registered(ManifestFixtures.manifest(1, 10, A, B));
        driver.initiate();
        driver.fence();
        // The operator lists only A: B stays required. The operator lists C too: C is required as well.
        driver.scopes(List.of(A, C))
                .declare(1, "ledger", "wallet", "transactions")
                .ok();
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeCoverage")).isEqualTo("VERIFIED_FROM_MANIFEST");
        assertThat(view.body().get("scopes").toString()).isEqualTo("[\"" + A + "\",\"" + C + "\"]");
        assertThat(view.body().get("expectedScopes").size()).isEqualTo(2);
        driver.reportAll("REASSERTING");
        driver.advance("REASSERTING").ok();
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        run(A, "run-1", 1).ok();
        run(C, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");
        run(B, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDocument"))
                .contains("\nscopes=" + A + "," + C + "\nexpected-scopes=" + A + "," + B + "\ncoverage=");
    }

    @Test
    void theDatabaseKeepsTheExpectedScopesOfTheDeclarationAndRefusesAnotherWrite() {
        registered(ManifestFixtures.manifest(1, 10, A, B));
        driver.initiate();
        driver.fence();
        driver.declare(1, "ledger", "wallet", "transactions").ok();
        assertThat(control.value("SELECT restore_scope_basis || ' ' || array_to_string(restore_expected_scopes, ',')"
                        + " FROM recovery_incident WHERE incident_id = '" + driver.incident + "'"))
                .isEqualTo("MANIFEST " + A + "," + B);
        // Removing a scope that the manifest stated, after the declaration, is refused by the database itself.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> control.execute(
                        "control_app",
                        "UPDATE recovery_incident SET restore_expected_scopes = '{}' WHERE incident_id = '"
                                + driver.incident + "'"))
                .hasStackTraceContaining("declared once, while fenced");
        // And its constraint accepts only a sorted list of distinct scopes, or an empty one, with a basis.
        String sorted = "ARRAY['" + A + "', '" + B + "']";
        assertThat(control.value("SELECT valid_expected_scopes('MANIFEST', " + sorted + ")"))
                .isEqualTo("t");
        assertThat(control.value("SELECT valid_expected_scopes('FLOOR', '{}'::text[])"))
                .isEqualTo("t");
        assertThat(control.value("SELECT valid_expected_scopes('MANIFEST', ARRAY['" + B + "', '" + A + "'])"))
                .isEqualTo("f");
        assertThat(control.value("SELECT valid_expected_scopes('MANIFEST', ARRAY['x'])"))
                .isEqualTo("f");
        assertThat(control.value("SELECT valid_expected_scopes('MANIFEST', NULL)"))
                .isEqualTo("f");
        assertThat(control.value("SELECT valid_expected_scopes(NULL, ARRAY['" + A + "'])"))
                .isEqualTo("f");
    }

    @Test
    void aSecondManifestIsNeverReadAsOneThatStatesNoScopeAndTheNewestThirdOneIsTheFloor() {
        // Checkpoint 1 is of the second format, checkpoint 2 of the third.
        registered(ManifestFixtures.manifest(1, 10));
        registered(ManifestFixtures.manifest(1, 11, A, B));
        driver.toReconciling(1, "ledger", "wallet", "transactions");
        ControlHarness.Answer view = driver.view().ok();
        // The declared set states nothing, so the coverage is not verified: it is unknown, with a floor.
        assertThat(view.text("scopeCoverage")).isEqualTo("UNKNOWN_LEGACY");
        assertThat(view.text("scopeBasis")).isEqualTo("FLOOR");
        assertThat(view.body().get("expectedScopes").size()).isEqualTo(2);
        run(A, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");
        run(B, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDocument")).contains("\ncoverage=UNKNOWN_LEGACY\n");
    }

    @Test
    void aSecondManifestAloneKeepsTheBehaviorAndTheDocumentOfBefore() {
        registered(ManifestFixtures.manifest(1, 10));
        driver.toReconciling(1, "ledger", "wallet", "transactions");
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeCoverage")).isEqualTo("UNKNOWN_LEGACY");
        assertThat(view.text("scopeBasis")).isEqualTo("NONE");
        run(A, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDocument"))
                .doesNotContain("expected-scopes=")
                .doesNotContain("coverage=")
                .doesNotContain("scopes=");
    }

    @Test
    void checkpointZeroHasTheFloorOfTheNewestThirdManifestAndAnEmptyFloorPasses() {
        registered(ManifestFixtures.manifest(1, 10, A, B));
        // Nothing is restored, and the scopes that the newest set states are still required.
        driver.toReconciling(0);
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeBasis")).isEqualTo("FLOOR");
        assertThat(view.text("scopeCoverage")).isEqualTo("UNKNOWN_LEGACY");
        run(A, "run-1", 0).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");
        run(B, "run-1", 0).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void aFloorThatStatesNoScopeNeedsNoRun() {
        registered(ManifestFixtures.manifest(1, 10, new String[0]));
        driver.toReconciling(0);
        assertThat(driver.view().ok().text("scopeBasis")).isEqualTo("FLOOR");
        driver.advance("AWAITING_AUTHORIZATION").ok();
        // And a run for any scope is a run for a scope that nothing states.
        driver.ticket(A).refused(409, "SCOPE_UNEXPECTED");
    }

    @Test
    void aSurvivingServiceKeepsScopesThatTheManifestNeverStatedSoNothingIsVerifiedFromTheManifestAlone() {
        registered(ManifestFixtures.manifest(1, 10, A, B));
        // Only the wallet is restored: the ledger and Transactions survive with whatever scopes they hold now. A scope
        // that exists only there (C) is in no manifest, so the operator has to list it, and nothing makes them.
        driver.initiate();
        driver.fence();
        driver.declare(1, "wallet").ok();
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeBasis")).isEqualTo("MANIFEST");
        assertThat(view.text("scopeCoverage")).isEqualTo("UNKNOWN_LEGACY");
        assertThat(view.body().get("expectedScopes").size()).isEqualTo(2);
        driver.reportAll("REASSERTING");
        driver.advance("REASSERTING").ok();
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        // The scopes of the manifest are still required, and a scope that nobody listed is refused, not seen.
        run(A, "run-1", 1).ok();
        run(B, "run-1", 1).ok();
        driver.ticket(C).refused(409, "SCOPE_UNEXPECTED");
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDocument"))
                .contains("\nexpected-scopes=" + A + "," + B + "\ncoverage=UNKNOWN_LEGACY\n");
    }

    @Test
    void aSurvivingServicesScopeThatTheOperatorListsIsRequiredAndTheCoverageSaysDeclaredOnly() {
        registered(ManifestFixtures.manifest(1, 10, A));
        driver.initiate();
        driver.fence();
        driver.scopes(List.of(C)).declare(1, "wallet").ok();
        assertThat(driver.view().ok().text("scopeCoverage")).isEqualTo("DECLARED_ONLY");
        driver.reportAll("REASSERTING");
        driver.advance("REASSERTING").ok();
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        run(A, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");
        run(C, "run-1", 1).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDocument"))
                .contains("\nscopes=" + C + "\nexpected-scopes=" + A + "\ncoverage=DECLARED_ONLY\n");
    }
}
