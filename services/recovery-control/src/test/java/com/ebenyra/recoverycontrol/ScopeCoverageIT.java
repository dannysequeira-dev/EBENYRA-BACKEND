package com.ebenyra.recoverycontrol;

import static com.ebenyra.recoverycontrol.ManifestFixtures.manifest;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.recoverycontrol.domain.BackupManifest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The declared scope list (ADR-022, option 1, N3 part 1). The list is what the operator declares: nothing here shows
 * that it names every scope that exists, and these tests do not claim it.
 */
class ScopeCoverageIT {

    private static final String A = EvidenceFixtures.SCOPE_A;
    private static final String B = EvidenceFixtures.SCOPE_B;
    private static final String C = "33333333-3333-4333-8333-333333333333.cccccccc-cccc-4ccc-8ccc-cccccccccccc";

    private ControlHarness control;
    private RecoveryDriver driver;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_scopes");
        control.registerTrust();
        // An open environment with one registered checkpoint, so that the next incident can restore it.
        control.openBySql();
        BackupManifest set = manifest(1, 10);
        control.post(
                        ControlCluster.BACKUP_REGISTRAR,
                        "/checkpoints/registrations",
                        Map.of("manifest", ManifestFixtures.encoded(set.canonical())))
                .ok();
        control.post(
                        ControlCluster.BACKUP_VERIFIER,
                        "/checkpoints/registrations/" + set.digest() + "/verification",
                        Map.of("verificationReportDigest", set.verificationReportDigest(), "outcome", "VERIFIED"))
                .ok();
        driver = new RecoveryDriver(control);
    }

    @AfterEach
    void stop() {
        control.close();
    }

    /** The incident, fenced, with a restore of checkpoint 1 that declares the scopes. */
    private void declared(String... scopes) {
        driver.scopes(List.of(scopes));
        driver.toReconciling(1, "wallet");
    }

    private ControlHarness.Answer run(String scope, String runId, String status, String... findings) {
        return driver.run(scope, runId, 1, status, findings);
    }

    @Test
    void aListThatIsNotAListOfScopesIsRefusedAndNothingIsDeclared() {
        driver.initiate();
        driver.fence();
        driver.scopes(List.of(A, B, A)).declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        driver.scopes(List.of()).declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        driver.scopes(List.of(A, "not a scope")).declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        driver.scopes(Arrays.asList(A, null)).declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        driver.scopes(List.of("x".repeat(81))).declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        List<String> tooMany = new ArrayList<>();
        for (int n = 0; n < 201; n++) {
            tooMany.add("scope-" + n);
        }
        driver.scopes(tooMany).declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        // A list belongs to a restore: nothing restored, nothing to cover.
        driver.scopes(List.of(A)).declare(0).refused(400, "INVALID_DECLARATION");
        assertThat(driver.phase()).isEqualTo("FENCED");
        assertThat(control.value("SELECT count(*) FROM recovery_incident WHERE restore_scopes IS NOT NULL"))
                .isEqualTo("0");
    }

    @Test
    void aDeclarationWithoutAListSaysThatCoverageIsUndeclaredAndKeepsTheBehaviorOfBefore() {
        driver.initiate();
        assertThat(driver.view().text("scopeCoverage")).isEqualTo("UNKNOWN_LEGACY");
        driver.fence();
        driver.declare(1, "wallet").ok();
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeCoverage")).isEqualTo("UNKNOWN_LEGACY");
        assertThat(view.body().get("scopes").size()).isZero();

        driver.reportAll("REASSERTING");
        driver.advance("REASSERTING").ok();
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        // Only one scope was run and nothing says that there is another: this is known limit N3, still open.
        run(A, "run-1", "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDocument")).doesNotContain("scopes=");
    }

    @Test
    void everyDeclaredScopeNeedsARunThatCountsAndASignedLineSaysWhichScopes() {
        declared(B, A);
        ControlHarness.Answer view = driver.view().ok();
        assertThat(view.text("scopeCoverage")).isEqualTo("DECLARED_ONLY");
        // Kept in one order, whatever order the operator wrote.
        assertThat(view.body().get("scopes").toString()).isEqualTo("[\"" + A + "\",\"" + B + "\"]");

        // Partial recovery: one of two scopes was run.
        run(A, "run-1", "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");
        assertThat(driver.phase()).isEqualTo("RECONCILING");

        // A scope that is not in the list is refused, with its ticket and with a statement that holds one.
        driver.ticket(C).refused(409, "SCOPE_UNEXPECTED");
        driver.reconciliation(driver.evidence().run(1, C, "run-1", 1, "PASSED")).refused(409, "SCOPE_UNEXPECTED");
        assertThat(control.value("SELECT count(*) FROM incident_evidence WHERE kind = 'RUN'"))
                .isEqualTo("1");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "SCOPE_NOT_EXAMINED");

        // The second scope is run, but its newest run found something: it does not count as examined and resolved.
        run(B, "run-1", "DISCREPANCIES", "finding-1").ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        run(B, "run-2", "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();

        // Both authorities sign a document that states the list, and the incident opens.
        String document = driver.binding().ok().text("evidenceDocument");
        assertThat(document).contains("\nscopes=" + A + "," + B + "\n");
        driver.approveBoth();
        driver.reopen().ok();
        assertThat(driver.phase()).isEqualTo("OPEN");
    }

    @Test
    void theListCannotChangeAfterItsDeclarationSoAScopeIsNeverAddedOrRemovedUnderTheAuthorities() {
        declared(A, B);
        // The same declaration again changes nothing; another list, or none, is not a second declaration.
        driver.scopes(List.of(A, B)).declare(1, "wallet").ok();
        driver.scopes(List.of(A)).declare(1, "wallet").refused(409, "RECOVERY_PHASE_BLOCKED");
        driver.scopes(List.of(A, B, C)).declare(1, "wallet").refused(409, "RECOVERY_PHASE_BLOCKED");
        driver.scopes(null).declare(1, "wallet").refused(409, "RECOVERY_PHASE_BLOCKED");
        assertThat(control.value("SELECT array_to_string(restore_scopes, ',') FROM recovery_incident"
                        + " WHERE incident_id = '" + driver.incident + "'"))
                .isEqualTo(A + "," + B);
        // The database refuses it too, whatever the application does.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> control.execute(
                        "control_app",
                        "UPDATE recovery_incident SET restore_scopes = '{x}' WHERE incident_id = '" + driver.incident
                                + "'"))
                .hasStackTraceContaining("declared once, while fenced");
    }

    @Test
    void aSubmissionAndTwoDeclarationsThatRaceLeaveOneListAndNoRunBeforeIt() throws Exception {
        driver.initiate();
        driver.fence();
        CountDownLatch go = new CountDownLatch(1);
        CompletableFuture<ControlHarness.Answer> first = CompletableFuture.supplyAsync(() -> {
            await(go);
            return driver.sibling().scopes(List.of(A)).declare(1, "wallet");
        });
        CompletableFuture<ControlHarness.Answer> second = CompletableFuture.supplyAsync(() -> {
            await(go);
            return driver.sibling().scopes(List.of(B)).declare(1, "wallet");
        });
        CompletableFuture<ControlHarness.Answer> submission = CompletableFuture.supplyAsync(() -> {
            await(go);
            return driver.reconciliation(driver.evidence().run(1, A, "run-1", 1, "PASSED"));
        });
        go.countDown();
        List<ControlHarness.Answer> declarations = List.of(first.join(), second.join());

        // Exactly one declaration won, the other was told that the restore was declared once, and the run that raced
        // them was refused because no run is accepted before reconciliation.
        assertThat(declarations.stream()
                        .filter(answer -> answer.status() == 200)
                        .count())
                .isEqualTo(1);
        declarations.stream()
                .filter(answer -> answer.status() != 200)
                .forEach(answer -> answer.refused(409, "RECOVERY_PHASE_BLOCKED"));
        submission.join().refused(409, "RECOVERY_PHASE_BLOCKED");
        assertThat(control.value("SELECT count(*) FROM incident_evidence")).isEqualTo("0");
        String kept = control.value("SELECT array_to_string(restore_scopes, ',') FROM recovery_incident"
                + " WHERE incident_id = '" + driver.incident + "'");
        assertThat(List.of(A, B)).contains(kept);
        assertThat(driver.view().text("phase")).isEqualTo("RESTORING");

        // The scope of the loser is now a scope that nobody declared.
        driver.reportAll("REASSERTING");
        driver.advance("REASSERTING").ok();
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        String loser = kept.equals(A) ? B : A;
        driver.ticket(loser).refused(409, "SCOPE_UNEXPECTED");
        run(kept, "run-1", "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
