package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.platform.core.Digests;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Incidents over HTTP and their database, up to the point where the two authorities decide. */
class IncidentLifecycleIT {

    private ControlHarness control;
    private RecoveryDriver driver;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_incidents");
        control.registerTrust();
        driver = new RecoveryDriver(control);
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private String head() {
        return control.value(
                "SELECT concat(epoch, ' ', phase, ' ', intake, ' ', latest_checkpoint_seq)" + " FROM control_head");
    }

    @Test
    void initiationAdvancesTheEpochOnceHoweverOftenItIsRepeated() {
        List<CompletableFuture<ControlHarness.Answer>> attempts = List.of(
                CompletableFuture.supplyAsync(() -> driver.initiate()),
                CompletableFuture.supplyAsync(() -> driver.initiate()));
        attempts.forEach(attempt -> assertThat(attempt.join().number("epoch")).isEqualTo(1));
        assertThat(driver.initiate().text("phase")).isEqualTo("FENCING");
        assertThat(head()).isEqualTo("1 FENCING f 0");
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'INCIDENT_INITIATED'"))
                .isEqualTo("1");

        control.post(
                        ControlCluster.RECOVERY_OPERATOR,
                        "/incidents",
                        Map.of("incidentId", driver.incident.toString(), "reason", "another reason"))
                .refused(409, "IDEMPOTENCY_CONFLICT");
        control.post(
                        ControlCluster.BACKUP_VERIFIER,
                        "/incidents",
                        Map.of("incidentId", UUID.randomUUID().toString(), "reason", "x"))
                .refused(403, "FORBIDDEN");
        assertThat(head()).isEqualTo("1 FENCING f 0");
    }

    @Test
    void aNewIncidentReplacesAnUnfinishedOne() {
        driver.toReconciling(0);
        RecoveryDriver next = new RecoveryDriver(control);
        assertThat(next.initiate().number("epoch")).isEqualTo(2);

        assertThat(driver.initiate().text("phase")).isEqualTo("SUPERSEDED");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "INCIDENT_SUPERSEDED");
        driver.reconciliation(new EvidenceFixtures(driver.incident, 1).run("scope-a", "run-1", 0, "PASSED"))
                .refused(409, "INCIDENT_SUPERSEDED");
        new RecoveryDriver(control).advance("RECONCILING").refused(404, "NOT_FOUND");
        assertThat(head()).isEqualTo("2 FENCING f 0");
    }

    @Test
    void fencingWaitsForTheQuietPeriodAndForEveryServiceThatStillAsks() {
        driver.initiate();
        driver.report("FENCED", "ledger", "transactions", "reconciliation");
        // The wallet asks, but its gate has not fenced yet.
        driver.leased("wallet", 0, "OPEN");
        assertThat(driver.completeFencing()).isFalse();
        control.clock.advance(Duration.ofSeconds(60));
        assertThat(driver.completeFencing()).isFalse();
        assertThat(driver.phase()).isEqualTo("FENCING");

        driver.report("FENCED", "wallet");
        assertThat(driver.completeFencing()).isTrue();
        assertThat(driver.completeFencing()).isFalse();
        assertThat(driver.phase()).isEqualTo("FENCED");
    }

    @Test
    void allAcknowledgementsDoNotShortenTheQuietPeriod() {
        driver.initiate();
        driver.reportAll("FENCED");
        control.clock.advance(Duration.ofSeconds(12));
        assertThat(driver.completeFencing()).isFalse();
        control.clock.advance(Duration.ofSeconds(6));
        assertThat(driver.completeFencing()).isTrue();
    }

    @Test
    void theDeadlineWorkerFencesAndTakesNoFurtherStep() throws Exception {
        control.close();
        // The real clock and worker, with the shortest allowed times: the lease time of one second and the
        // transaction timeout that the services enforce give a quiet period of eight seconds.
        control = new ControlHarness(
                "db_it_incidents_worker",
                new ControlHarness.Options(
                        true,
                        true,
                        List.of("--EBENYRA_RECOVERY_LEASE_TTL=1s", "--EBENYRA_RECOVERY_TRANSACTION_TIMEOUT=5s")));
        control.registerTrust();
        driver = new RecoveryDriver(control);
        long started = System.nanoTime();
        driver.initiate();

        while (!driver.phase().equals("FENCED")) {
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(30));
            Thread.onSpinWait();
            Thread.yield();
        }
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofSeconds(8));
        java.util.concurrent.TimeUnit.SECONDS.sleep(3);
        assertThat(driver.phase()).isEqualTo("FENCED");
    }

    @Test
    void anInterruptedRecoveryResumesAtItsPhase() {
        driver.initiate();
        control.restart();
        assertThat(driver.phase()).isEqualTo("FENCING");
        // The deadline was persisted with the incident, so it survives the restart.
        assertThat(driver.completeFencing()).isFalse();
        driver.fence();
        control.restart();
        driver.declare(0).ok();
        control.restart();
        driver.advance("REASSERTING").refused(409, "RECOVERY_PHASE_BLOCKED");
        driver.report("REASSERTING", "ledger", "wallet", "transactions");
        control.restart();
        driver.advance("REASSERTING").refused(409, "RECOVERY_PHASE_BLOCKED");
        driver.report("REASSERTING", "reconciliation");
        driver.advance("REASSERTING").ok();
        control.restart();
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        control.restart();
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        control.restart();
        assertThat(driver.phase()).isEqualTo("AWAITING_AUTHORIZATION");
        driver.binding().ok();
    }

    @Test
    void noOperatorStepSkipsAPhaseOrOpens() {
        driver.initiate();
        for (String target : List.of(
                "OPEN", "FENCED", "RESTORING", "REASSERTING", "RECONCILING", "AWAITING_AUTHORIZATION", "LEGACY")) {
            driver.advance(target).refused(409, "RECOVERY_PHASE_BLOCKED");
        }
        driver.declare(0).refused(409, "RECOVERY_PHASE_BLOCKED");
        assertThat(head()).isEqualTo("1 FENCING f 0");
        driver.fence();
        driver.advance("OPEN").refused(409, "RECOVERY_PHASE_BLOCKED");
        assertThat(driver.phase()).isEqualTo("FENCED");
    }

    @Test
    void aRestoreIsDeclaredOnceAndOnlyFromARegisteredCheckpoint() {
        driver.initiate();
        driver.fence();
        // The first epoch restores nothing, and nothing unregistered can be named at all.
        driver.declare(1, "wallet").refused(400, "INVALID_DECLARATION");
        driver.declare(0, "wallet").refused(400, "INVALID_DECLARATION");
        driver.declare(0, "casino").refused(400, "INVALID_DECLARATION");
        assertThat(driver.declare(0).ok().text("phase")).isEqualTo("RESTORING");
        assertThat(driver.declare(0).ok().text("phase")).isEqualTo("RESTORING");
        driver.declare(1, "wallet").refused(409, "RECOVERY_PHASE_BLOCKED");

        RecoveryDriver second = new RecoveryDriver(control);
        second.initiate();
        second.fence();
        second.declare(1, "wallet").refused(409, "CHECKPOINT_UNKNOWN");
        assertThat(second.phase()).isEqualTo("FENCED");
    }

    @Test
    void eachServiceStatesOnlyItsOwnEvidence() {
        driver.toReasserting(0);
        byte[] pass = driver.evidence().pass(1, 0);
        driver.reconciliation(pass).refused(403, "FORBIDDEN");
        driver.operator(pass).refused(403, "FORBIDDEN");
        driver.submit(ControlCluster.serviceToken("wallet"), pass).refused(403, "FORBIDDEN");
        driver.transactions(driver.evidence().run("scope-a", "run-1", 0, "PASSED"))
                .refused(403, "FORBIDDEN");
        driver.transactions(driver.evidence().escalation("e-1", "wallet", "op-1"))
                .ok();
        // The one who raises an escalation cannot review it.
        driver.transactions(driver.evidence().review("e-1")).refused(403, "FORBIDDEN");
        driver.operator(driver.evidence().review("e-2")).refused(400, "INVALID_EVIDENCE");
        driver.operator(driver.evidence().review("e-1")).ok();
        assertThat(control.value("SELECT count(*) FROM incident_evidence")).isEqualTo("2");
    }

    @Test
    void evidenceIsKeptOnceAndGatesEachPhase() {
        driver.toReasserting(0);
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().pass(1, 3)).ok();
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().pass(2, 0)).ok();
        // The same statement again changes nothing; another one under its key is refused.
        String entries = control.value("SELECT count(*) FROM control_log");
        driver.transactions(driver.evidence().pass(2, 0)).ok();
        assertThat(control.value("SELECT count(*) FROM control_log")).isEqualTo(entries);
        driver.transactions(driver.evidence().pass(2, 1)).refused(409, "EVIDENCE_CONFLICT");
        driver.advance("RECONCILING").ok();

        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.binding().refused(409, "EVIDENCE_INCOMPLETE");
        driver.reconciliation(driver.evidence().run("scope-b", "run-2", 0, "INCONCLUSIVE"))
                .ok();
        driver.transactions(driver.evidence().quarantine("finding-1")).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().applied("finding-1")).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.reconciliation(driver.evidence().run("scope-b", "run-3", 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    /** A quarantine that the control plane kept and that Transactions never applied isolates nothing. */
    @Test
    void aKeptQuarantineThatIsNotStatedAsAppliedBlocksTheFreezeUntilItIs() {
        driver.toReconciling(0);
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1"))
                .ok();
        driver.transactions(driver.evidence().quarantine("finding-1")).ok();

        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        // Transactions cannot state that it applied what the control plane never kept.
        driver.transactions(driver.evidence().applied("finding-1", Digests.sha256Hex("other")))
                .refused(409, "QUARANTINE_NOT_KEPT");
        driver.transactions(driver.evidence().applied("finding-1")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    /**
     * Transactions applies a quarantine only while it reconciles, so the control plane keeps none in any other
     * phase: the incident that awaits authorization neither takes one nor loses its freeze to one.
     */
    @Test
    void aQuarantineStatedWhileTheIncidentAwaitsAuthorizationIsRefusedAndChangesNothing() {
        driver.toReconciling(0);
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1"))
                .ok();
        driver.reconciliation(driver.evidence().run("scope-a", "run-2", 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        String frozen = driver.binding().ok().text("evidenceDigest");
        String kept = control.value("SELECT count(*) FROM incident_evidence");

        driver.transactions(driver.evidence().quarantine("finding-1")).refused(409, "RECOVERY_PHASE_BLOCKED");

        assertThat(control.value("SELECT count(*) FROM incident_evidence")).isEqualTo(kept);
        assertThat(driver.phase()).isEqualTo("AWAITING_AUTHORIZATION");
        assertThat(driver.binding().ok().text("evidenceDigest")).isEqualTo(frozen);
        driver.approveBoth();
        driver.reopen().ok();
    }

    @Test
    void aQuarantineOfAFindingOfAnOlderRunOrOfAnotherScopeIsRefusedAtTheEndpoint() {
        driver.toReconciling(0);
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1"))
                .ok();
        driver.reconciliation(driver.evidence().run("scope-a", "run-2", 0, "INCONCLUSIVE", "finding-2"))
                .ok();

        // The newest run of the scope could not conclude, and the older one is superseded.
        driver.transactions(driver.evidence().quarantine("finding-1")).refused(409, "QUARANTINE_NOT_CURRENT");
        driver.transactions(driver.evidence().quarantine("finding-2")).refused(409, "QUARANTINE_NOT_CURRENT");

        driver.reconciliation(driver.evidence().run("scope-a", "run-3", 0, "DISCREPANCIES", "finding-3"))
                .ok();
        String hash = Digests.sha256Hex("finding-3");
        driver.transactions(driver.evidence()
                        .quarantine(
                                "finding-3", "OPERATION", "subject-finding-3", "operation-finding-3", hash, "scope-b"))
                .refused(409, "QUARANTINE_MISMATCH");
        driver.transactions(driver.evidence().quarantine("finding-3")).ok();
    }

    @Test
    void aSecondQuarantineOfAKeptSubjectWithAnotherOperationIsRefusedAtTheEndpoint() {
        driver.toReconciling(0);
        driver.reconciliation(driver.evidence()
                        .run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2@finding-1"))
                .ok();
        driver.transactions(driver.evidence().quarantine("finding-1")).ok();

        driver.transactions(driver.evidence()
                        .quarantine(
                                "finding-2",
                                "OPERATION",
                                "subject-finding-1",
                                "operation-finding-2",
                                Digests.sha256Hex("finding-2")))
                .refused(409, "QUARANTINE_CONFLICT");
    }

    /**
     * One wallet is discrepant and its finding is quarantined and applied, and one wallet could not be examined:
     * the run is stated INCONCLUSIVE, and no completeness of the quarantines makes the incident eligible.
     */
    @Test
    void aRunThatLeftAWalletUnexaminedKeepsTheIncidentFromAwaitingEvenWithEveryFindingQuarantined() {
        driver.toReconciling(0);
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "INCONCLUSIVE", "finding-1"))
                .ok();

        driver.transactions(driver.evidence().quarantine("finding-1")).refused(409, "QUARANTINE_NOT_CURRENT");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.binding().refused(409, "EVIDENCE_INCOMPLETE");
    }

    @Test
    void aQuarantineThatIsNotTheProposalOfItsFindingIsRefusedAtTheEndpoint() {
        driver.toReasserting(0);
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2!"))
                .ok();

        String hash = Digests.sha256Hex("finding-1");
        driver.transactions(
                        driver.evidence().quarantine("finding-1", "OPERATION", "another", "operation-finding-1", hash))
                .refused(409, "QUARANTINE_MISMATCH");
        driver.transactions(driver.evidence().quarantine("finding-1", "OPERATION", "subject-finding-1", "random", hash))
                .refused(409, "QUARANTINE_MISMATCH");
        // A lost effect of an operation that succeeded cannot be quarantined at all.
        driver.transactions(driver.evidence().quarantine("finding-2")).refused(409, "QUARANTINE_NOT_ALLOWED");
        driver.transactions(driver.evidence().quarantine("finding-9")).refused(409, "QUARANTINE_WITHOUT_FINDING");
        driver.transactions(driver.evidence().quarantine("finding-1")).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
    }

    @Test
    void aReassertionOfOneScopeOrWithStepsToRetryNeverLetsTheIncidentLeaveReassertion() {
        driver.toReasserting(0);
        // The incident can be read, with the checkpoint that it declared to restore ("-" when it restores nothing).
        ControlHarness.Answer view = control.get(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + driver.incident)
                .ok();
        assertThat(view.text("phase")).isEqualTo("REASSERTING");
        assertThat(view.text("checkpointDigest")).isEqualTo("-");
        driver.transactions(driver.evidence().pass(1, "tenant.book", 0, 0)).ok();
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().pass(2, "ALL", 0, 3)).ok();
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().pass(3, "ALL", 0, 0)).ok();
        driver.advance("RECONCILING").ok();
    }

    @Test
    void anAuthorityCanComputeTheFrozenDigestItself() {
        driver.toAwaiting();
        JsonNode binding = driver.binding().ok().body();

        String document = binding.get("evidenceDocument").asString();
        assertThat(Digests.sha256Hex(document))
                .isEqualTo(binding.get("evidenceDigest").asString());
        assertThat(document)
                .contains("incident=" + driver.incident + "\n")
                .contains("control-head-at-freeze=" + binding.get("controlHead").asString() + "\n");
        for (JsonNode item : binding.get("items")) {
            assertThat(Digests.sha256Hex(
                            Base64.getDecoder().decode(item.get("statement").asString())))
                    .isEqualTo(item.get("digest").asString());
        }
        assertThat(binding.get("items").size()).isEqualTo(2);
        assertThat(binding.get("checkpointDigest").asString()).isEqualTo("-");
    }

    @Test
    void newEvidenceUnfreezesAndANewFreezeHasAnotherDigest() {
        driver.toAwaiting();
        String frozen = driver.binding().ok().text("evidenceDigest");

        // Repeating kept evidence changes nothing.
        assertThat(driver.reconciliation(driver.evidence().run("scope-a", "run-1", 0, "PASSED"))
                        .ok()
                        .text("phase"))
                .isEqualTo("AWAITING_AUTHORIZATION");
        assertThat(driver.reconciliation(driver.evidence().run("scope-a", "run-2", 0, "PASSED"))
                        .ok()
                        .text("phase"))
                .isEqualTo("RECONCILING");
        assertThat(control.value("SELECT concat(evidence_digest, '|', control_head_at_freeze) FROM recovery_incident"))
                .isEqualTo("|");
        driver.binding().refused(409, "EVIDENCE_INCOMPLETE");
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDigest")).isNotEqualTo(frozen);
    }
}
