package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.identity.Digests;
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
        driver.reconciliation(
                        new EvidenceFixtures(driver.incident, 1).run(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED"))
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
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED").ok();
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
        driver.transactions(driver.evidence().run(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED"))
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
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1")
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.binding().refused(409, "EVIDENCE_INCOMPLETE");
        driver.run(EvidenceFixtures.SCOPE_B, "run-2", 0, "INCONCLUSIVE").ok();
        driver.transactions(driver.evidence().quarantine("finding-1")).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().applied("finding-1")).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.run(EvidenceFixtures.SCOPE_B, "run-3", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    /** A quarantine that the control plane kept and that Transactions never applied isolates nothing. */
    @Test
    void aKeptQuarantineThatIsNotStatedAsAppliedBlocksTheFreezeUntilItIs() {
        driver.toReconciling(0);
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1")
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
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1")
                .ok();
        driver.run(EvidenceFixtures.SCOPE_A, "run-2", 0, "PASSED").ok();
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
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1")
                .ok();
        driver.run(EvidenceFixtures.SCOPE_A, "run-2", 0, "INCONCLUSIVE", "finding-2")
                .ok();

        // The newest run of the scope could not conclude, and the older one is superseded.
        driver.transactions(driver.evidence().quarantine("finding-1")).refused(409, "QUARANTINE_NOT_CURRENT");
        driver.transactions(driver.evidence().quarantine("finding-2")).refused(409, "QUARANTINE_NOT_CURRENT");

        driver.run(EvidenceFixtures.SCOPE_A, "run-3", 0, "DISCREPANCIES", "finding-3")
                .ok();
        String hash = Digests.sha256Hex("finding-3");
        driver.transactions(driver.evidence()
                        .quarantine(
                                "finding-3",
                                "OPERATION",
                                "subject-finding-3",
                                "operation-finding-3",
                                hash,
                                EvidenceFixtures.SCOPE_B))
                .refused(409, "QUARANTINE_MISMATCH");
        driver.transactions(driver.evidence().quarantine("finding-3")).ok();
    }

    @Test
    void aSecondQuarantineOfAKeptSubjectWithAnotherOperationIsRefusedAtTheEndpoint() {
        driver.toReconciling(0);
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2@finding-1")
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
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "INCONCLUSIVE", "finding-1")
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
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2!")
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

        // Repeating kept evidence changes nothing, and a statement that is kept needs no ticket again.
        assertThat(driver.reconciliation(driver.evidence().run(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED"))
                        .ok()
                        .text("phase"))
                .isEqualTo("AWAITING_AUTHORIZATION");
        assertThat(driver.run(EvidenceFixtures.SCOPE_A, "run-2", 0, "PASSED")
                        .ok()
                        .text("phase"))
                .isEqualTo("RECONCILING");
        assertThat(control.value("SELECT concat(evidence_digest, '|', control_head_at_freeze) FROM recovery_incident"))
                .isEqualTo("|");
        driver.binding().refused(409, "EVIDENCE_INCOMPLETE");
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.binding().ok().text("evidenceDigest")).isNotEqualTo(frozen);
    }

    private String keptRuns() {
        return control.value("SELECT coalesce(string_agg(run_scope || '#' || run_sequence || ':' || run_status,"
                + " ',' ORDER BY run_scope, run_sequence), '-') FROM incident_evidence WHERE kind = 'RUN'");
    }

    @Test
    void aTicketIsIssuedPerScopeInIncreasingOrderAndLogged() {
        driver.toReconciling(0);
        assertThat(driver.ticketSequence(EvidenceFixtures.SCOPE_A)).isEqualTo(1);
        assertThat(driver.ticketSequence(EvidenceFixtures.SCOPE_A)).isEqualTo(2);
        assertThat(driver.ticketSequence(EvidenceFixtures.SCOPE_B)).isEqualTo(1);
        assertThat(driver.ticketSequence(EvidenceFixtures.SCOPE_A)).isEqualTo(3);
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'RUN_TICKET'"))
                .isEqualTo("4");
        assertThat(control.value("SELECT count(*) FROM run_ticket")).isEqualTo("4");

        // Only Reconciliation asks, and only for a scope that names a tenant and a book, while runs are accepted.
        driver.control()
                .post(
                        ControlCluster.serviceToken("transactions"),
                        "/incidents/" + driver.incident + "/runs",
                        Map.of(
                                "tenantId",
                                UUID.randomUUID().toString(),
                                "bookId",
                                UUID.randomUUID().toString()))
                .refused(403, "FORBIDDEN");
        driver.control()
                .post(
                        ControlCluster.serviceToken("reconciliation"),
                        "/incidents/" + driver.incident + "/runs",
                        Map.of("tenantId", UUID.randomUUID().toString()))
                .refused(400, "INVALID_REQUEST");
        assertThat(control.value("SELECT count(*) FROM run_ticket")).isEqualTo("4");
    }

    @Test
    void noTicketIsIssuedBeforeTheIncidentReconciles() {
        driver.toReasserting(0);
        driver.ticket(EvidenceFixtures.SCOPE_A).refused(409, "RECOVERY_PHASE_BLOCKED");
        assertThat(control.value("SELECT count(*) FROM run_ticket")).isEqualTo("0");
    }

    @Test
    void aRunThatDoesNotHoldTheHighestTicketOfItsScopeIsSupersededAndNeverKept() {
        driver.toReconciling(0);
        EvidenceFixtures evidence = driver.evidence();
        // A run states a ticket that was never issued, or a scope that has no ticket.
        driver.reconciliation(evidence.run(1, EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED"))
                .refused(409, "RUN_SUPERSEDED");

        long first = driver.ticketSequence(EvidenceFixtures.SCOPE_A);
        long second = driver.ticketSequence(EvidenceFixtures.SCOPE_A);
        assertThat(List.of(first, second)).containsExactly(1L, 2L);
        driver.reconciliation(evidence.run(first, EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED"))
                .refused(409, "RUN_SUPERSEDED");
        driver.reconciliation(evidence.run(second + 1, EvidenceFixtures.SCOPE_A, "run-3", 0, "PASSED"))
                .refused(409, "RUN_SUPERSEDED");
        driver.reconciliation(evidence.run(1, EvidenceFixtures.SCOPE_B, "run-1", 0, "PASSED"))
                .refused(409, "RUN_SUPERSEDED");
        assertThat(keptRuns()).isEqualTo("-");

        driver.reconciliation(evidence.run(second, EvidenceFixtures.SCOPE_A, "run-2", 0, "PASSED"))
                .ok();
        assertThat(keptRuns()).isEqualTo(EvidenceFixtures.SCOPE_A + "#2:PASSED");
    }

    /** Run X begins first and Run Y later, so Y holds the higher ticket; X arrives last and cannot be newest. */
    @Test
    void anOlderRunThatArrivesLastCannotBecomeTheNewest() {
        driver.toReconciling(0);
        EvidenceFixtures evidence = driver.evidence();
        long older = driver.ticketSequence(EvidenceFixtures.SCOPE_A);
        long newer = driver.ticketSequence(EvidenceFixtures.SCOPE_A);

        driver.reconciliation(evidence.run(newer, EvidenceFixtures.SCOPE_A, "run-2", 0, "PASSED"))
                .ok();
        // The older run found discrepancies. By arrival order it would be the newest; by ticket it is superseded.
        driver.reconciliation(evidence.run(older, EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1"))
                .refused(409, "RUN_SUPERSEDED");
        assertThat(keptRuns()).isEqualTo(EvidenceFixtures.SCOPE_A + "#2:PASSED");
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void aTicketAskedWhileTheIncidentAwaitsChangesNoEvidenceAndAKeptRunStaysKept() {
        driver.toAwaiting();
        long begun = driver.ticketSequence(EvidenceFixtures.SCOPE_A);
        assertThat(begun).isEqualTo(2);
        // The run of ticket 1 is kept already and stays the newest kept run until ticket 2 is kept.
        assertThat(keptRuns()).isEqualTo(EvidenceFixtures.SCOPE_A + "#1:PASSED");
        driver.reconciliation(driver.evidence().run(1, EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED"))
                .ok();
    }

    @Test
    void aFindingIdentifierNamesOneFindingOfOneScopeInTheWholeIncident() {
        driver.toReconciling(0);
        driver.run(EvidenceFixtures.SCOPE_A, "run-1", 0, "DISCREPANCIES", "finding-1")
                .ok();
        // Another scope cannot state the identifier: it would name a finding of the first scope.
        long other = driver.ticketSequence(EvidenceFixtures.SCOPE_B);
        driver.reconciliation(driver.evidence()
                        .run(other, EvidenceFixtures.SCOPE_B, "run-2", 0, "DISCREPANCIES", "finding-1"))
                .refused(409, "FINDING_ID_REUSED");
        assertThat(keptRuns()).isEqualTo(EvidenceFixtures.SCOPE_A + "#1:DISCREPANCIES");
        // A new identifier in the other scope is fine, and the first scope may state its own again later.
        driver.reconciliation(driver.evidence()
                        .run(other, EvidenceFixtures.SCOPE_B, "run-2", 0, "DISCREPANCIES", "finding-2"))
                .ok();
        driver.run(EvidenceFixtures.SCOPE_A, "run-3", 0, "DISCREPANCIES", "finding-1")
                .ok();
        assertThat(control.value("SELECT string_agg(finding_id || '@' || length(scope), ',' ORDER BY finding_id)"
                        + " FROM incident_finding"))
                .isEqualTo("finding-1@73,finding-2@73");
        // A finding of the second scope cannot be quarantined under the first, and the first scope's cannot either.
        driver.transactions(driver.evidence().quarantine("finding-2")).refused(409, "QUARANTINE_MISMATCH");
    }

    @Test
    void ticketsAndSubmissionsThatRaceAreOrderedByTheControlPlane() {
        // Twelve outstanding tickets at once are more than the default bound of five, so this test states the ceiling.
        control.restart(new ControlHarness.Options(
                true, false, List.of("--EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE=20")));
        driver.toReconciling(0);
        // Many tickets of one scope asked at once are all different and have no gap.
        List<CompletableFuture<Long>> asked = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            asked.add(CompletableFuture.supplyAsync(() -> driver.ticketSequence(EvidenceFixtures.SCOPE_A)));
        }
        List<Long> sequences =
                asked.stream().map(CompletableFuture::join).sorted().toList();
        assertThat(sequences).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L);

        // The run of ticket 12 and the run of ticket 11 are submitted together: only the first can be kept.
        EvidenceFixtures evidence = driver.evidence();
        CompletableFuture<ControlHarness.Answer> older = CompletableFuture.supplyAsync(
                () -> driver.reconciliation(evidence.run(11, EvidenceFixtures.SCOPE_A, "run-11", 0, "PASSED")));
        CompletableFuture<ControlHarness.Answer> newer = CompletableFuture.supplyAsync(
                () -> driver.reconciliation(evidence.run(12, EvidenceFixtures.SCOPE_A, "run-12", 0, "PASSED")));
        older.join().refused(409, "RUN_SUPERSEDED");
        newer.join().ok();
        assertThat(keptRuns()).isEqualTo(EvidenceFixtures.SCOPE_A + "#12:PASSED");

        // A ticket asked while the run of the previous one is submitted: whichever the database orders first, the
        // run is either kept before the new ticket or superseded by it, and never kept below a ticket that is
        // already issued.
        for (int round = 0; round < 8; round++) {
            long held = driver.ticketSequence(EvidenceFixtures.SCOPE_A);
            CompletableFuture<ControlHarness.Answer> submitted = CompletableFuture.supplyAsync(() ->
                    driver.reconciliation(evidence.run(held, EvidenceFixtures.SCOPE_A, "run-" + held, 0, "PASSED")));
            CompletableFuture<Long> next =
                    CompletableFuture.supplyAsync(() -> driver.ticketSequence(EvidenceFixtures.SCOPE_A));
            ControlHarness.Answer answer = submitted.join();
            assertThat(next.join()).isEqualTo(held + 1);
            assertThat(answer.status()).isIn(200, 409);
            if (answer.status() == 409) {
                assertThat(answer.text("code")).isEqualTo("RUN_SUPERSEDED");
            }
        }
        // Each kept run held the highest ticket when it was kept: in the log, no run entry follows a higher ticket.
        assertThat(control.value("SELECT count(*) FROM incident_evidence e WHERE e.kind = 'RUN' AND EXISTS ("
                        + "SELECT 1 FROM run_ticket t WHERE t.incident_id = e.incident_id AND t.scope = e.run_scope"
                        + " AND t.run_sequence > e.run_sequence AND t.log_seq < e.log_seq)"))
                .isEqualTo("0");
    }

    // ---- ADR-024 slice H1-C: reassertion is complete only when every unfinished operation was examined ----

    private static final String OP = "00000000-0000-4000-8000-00000000000a";
    private static final String SCOPE = EvidenceFixtures.SCOPE_A;

    private static String stuckLine(String operationClass) {
        return EvidenceFixtures.line(OP, "LEDGER_POST", operationClass, "LEDGER_POST");
    }

    /** A pass/2 that began with, and examined, the one operation and left it where it was. */
    private byte[] quietPassOver(int pass, String operationClass, String... escalations) {
        return driver.evidence()
                .pass(
                        pass,
                        "ALL",
                        0,
                        0,
                        1,
                        EvidenceFixtures.inventoryDigest(stuckLine(operationClass)),
                        1,
                        1,
                        escalations);
    }

    private byte[] stuck(int pass, String operationClass) {
        return driver.evidence().operation(pass, OP, SCOPE, "DEPOSIT", "LEDGER_POST", "LEDGER_POST", operationClass);
    }

    @Test
    void aPassOfVersionOneNeverEndsReassertionOfAnIncidentWithADeclaredRestore() {
        driver.toReasserting(0);
        driver.transactions(driver.evidence().legacyPass(1, 0)).ok();
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().pass(2, 0)).ok();
        driver.advance("RECONCILING").ok();
    }

    @Test
    void aRunOfVersionTwoNeverCountsForAnIncidentWithADeclaredRestore() {
        driver.toReconciling(0);
        long sequence = driver.ticketSequence(SCOPE);
        driver.reconciliation(driver.evidence().run2(sequence, SCOPE, "run-" + sequence, 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        // The run/3 that states what it read is the run that counts.
        driver.run(SCOPE, "run-9", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void aPassIsNotFinishedUntilItsOperationsRecomputeItsInventory() {
        driver.toReasserting(0);
        driver.transactions(stuck(1, "UNDISPATCHED")).ok();
        // The pass states a digest over another class than the operation was kept with.
        driver.transactions(quietPassOver(1, "IDENTITY_CONFLICT", "e-a")).ok();
        driver.transactions(driver.evidence().escalation("e-a", "wallet", OP, "LEDGER_POST", "UNFINISHED_UNDISPATCHED"))
                .ok();
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        // A pass that applied nothing, retries nothing and examined fewer operations than it began with is refused.
        driver.transactions(driver.evidence().pass(2, "ALL", 0, 0, 1, EvidenceFixtures.inventoryDigest("x"), 1, 0))
                .refused(400, "INVALID_EVIDENCE");
    }

    @Test
    void anOperationIsAcceptedOnlyFromTransactionsAndOnlyWhileTheIncidentReasserts() {
        driver.toReasserting(0);
        byte[] operation = stuck(1, "UNDISPATCHED");
        driver.reconciliation(operation).refused(403, "FORBIDDEN");
        driver.operator(operation).refused(403, "FORBIDDEN");
        driver.submit(ControlCluster.serviceToken("wallet"), operation).refused(403, "FORBIDDEN");
        driver.transactions(operation).ok();
        // Stated again it changes nothing; the same key with other content is refused.
        String entries = control.value("SELECT count(*) FROM control_log");
        driver.transactions(operation).ok();
        assertThat(control.value("SELECT count(*) FROM control_log")).isEqualTo(entries);
        driver.transactions(stuck(1, "IDENTITY_CONFLICT")).refused(409, "EVIDENCE_CONFLICT");
        // Bound to another epoch than the incident's.
        driver.transactions(new EvidenceFixtures(driver.incident, driver.epoch() + 1)
                        .operation(2, OP, SCOPE, "DEPOSIT", "LEDGER_POST", "LEDGER_POST", "UNDISPATCHED"))
                .refused(400, "INVALID_EVIDENCE");
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(quietPassOver(2, "UNDISPATCHED", "e-a")).ok();
    }

    @Test
    void anEscalatedUnfinishedOperationKeepsTheIncidentIneligibleEvenAfterAnOperatorReviewedIt() {
        driver.toReasserting(0);
        driver.transactions(stuck(1, "UNDISPATCHED")).ok();
        driver.transactions(driver.evidence().escalation("e-a", "wallet", OP, "LEDGER_POST", "UNFINISHED_UNDISPATCHED"))
                .ok();
        driver.transactions(quietPassOver(1, "UNDISPATCHED", "e-a")).ok();
        // Nothing but a pass that ended the operation supersedes its escalation: a resolution without that is refused.
        driver.transactions(driver.evidence().resolution("e-a", 1)).refused(409, "ESCALATION_NOT_RESOLVED");
        driver.advance("RECONCILING").ok();

        // The run read the operation as pending, exactly as the pass left it, and found nothing else.
        driver.runReading(SCOPE, "run-1", 0, "INCONCLUSIVE", List.of(OP)).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.operator(driver.evidence().review("e-a")).ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        // Even with a run that passed (which a pending operation cannot give) the review does not clear it.
        driver.runReading(SCOPE, "run-2", 0, "PASSED", List.of(OP)).ok();
        ControlHarness.Answer refused = driver.advance("AWAITING_AUTHORIZATION");
        refused.refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(refused.text("message")).contains("a review never clears it");
        assertThat(driver.phase()).isEqualTo("RECONCILING");
    }

    @Test
    void anOperationThatALaterPassFinishedLetsTheIncidentBeAuthorized() {
        driver.toReasserting(0);
        driver.transactions(stuck(1, "UNDISPATCHED")).ok();
        driver.transactions(driver.evidence().escalation("e-a", "wallet", OP, "LEDGER_POST", "UNFINISHED_UNDISPATCHED"))
                .ok();
        driver.transactions(quietPassOver(1, "UNDISPATCHED", "e-a")).ok();
        // Pass 2: the owner now confirms the operation to the end, and Transactions finishes it.
        driver.transactions(driver.evidence().operation(2, OP, SCOPE, "DEPOSIT", "LEDGER_POST", "DONE", "CONFIRMED"))
                .ok();
        driver.transactions(driver.evidence().resolution("e-a", 2)).ok();
        driver.transactions(driver.evidence()
                        .pass(
                                2,
                                "ALL",
                                0,
                                0,
                                1,
                                EvidenceFixtures.inventoryDigest(
                                        EvidenceFixtures.line(OP, "LEDGER_POST", "CONFIRMED", "DONE")),
                                0,
                                1))
                .ok();
        // That pass moved an operation, so it is not the pass that ends reassertion.
        driver.advance("RECONCILING").refused(409, "EVIDENCE_INCOMPLETE");
        driver.transactions(driver.evidence().pass(3, 0)).ok();
        driver.advance("RECONCILING").ok();

        driver.run(SCOPE, "run-1", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        // The incident is eligible as it always was: the evidence names the operations that it rests on.
        String document = driver.binding().ok().body().get("evidenceDocument").asString();
        assertThat(document).contains("\npass-inventories=").contains("\noperations=2:");
        driver.approveBoth();
        driver.reopen().ok();
    }

    @Test
    void aRunThatReadOtherPendingOperationsThanThePassLeftUnfinishedIsIncomplete() {
        driver.toReconciling(0);
        // The pass left nothing unfinished and the run read an operation as pending: one appeared, or was lost.
        driver.runReading(SCOPE, "run-1", 0, "PASSED", List.of(OP)).ok();
        ControlHarness.Answer refused = driver.advance("AWAITING_AUTHORIZATION");
        refused.refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(refused.text("message")).contains("read 1 pending operations and the last pass left 0");
        // The newest run of the scope decides: a later run that read none is the one that counts.
        driver.run(SCOPE, "run-2", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }
}
