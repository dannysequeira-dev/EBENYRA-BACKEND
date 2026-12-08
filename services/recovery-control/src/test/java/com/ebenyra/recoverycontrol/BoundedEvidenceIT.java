package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.platform.core.Actor;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.recoverycontrol.application.EvidenceService;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceLimits;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * N4: the evidence of one incident is bounded, and deciding about it never reads a statement again. Every test has a
 * database of its own.
 */
class BoundedEvidenceIT {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BoundedEvidenceIT.class);

    private static final String A = EvidenceFixtures.SCOPE_A;
    private static final String B = EvidenceFixtures.SCOPE_B;

    private ControlHarness control;
    private RecoveryDriver driver;

    private void start(String database, String... settings) {
        control = new ControlHarness(database, new ControlHarness.Options(true, false, List.of(settings)));
        control.registerTrust();
        driver = new RecoveryDriver(control);
    }

    @AfterEach
    void stop() {
        if (control != null) {
            control.close();
        }
    }

    private String count(String table) {
        return control.value("SELECT count(*) FROM " + table);
    }

    /** Every column of the evidence that the control plane may read once its statements cannot be read. */
    private void hideTheStatements() {
        String columns = control.value("SELECT string_agg(column_name, ',') FROM information_schema.columns"
                + " WHERE table_name = 'incident_evidence' AND column_name <> 'body'");
        control.execute(
                "control_owner",
                "REVOKE SELECT ON incident_evidence FROM control_app",
                "GRANT SELECT (" + columns + ") ON incident_evidence TO control_app");
    }

    private void showTheStatements() {
        control.execute("control_owner", "GRANT SELECT ON incident_evidence TO control_app");
    }

    @Test
    void everyDecisionIsTakenFromTheSummaryAloneBecauseTheStatementsCanNotBeReadAtAll() {
        start("db_it_bounded_body");
        driver.toReasserting(0);
        hideTheStatements();
        // The runtime role cannot read a statement: this is what the rest of the test stands on.
        assertThatThrownBy(() -> control.value("SELECT body FROM incident_evidence"))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> control.value("SELECT * FROM incident_evidence"))
                .hasStackTraceContaining("permission denied");

        // Reassertion, an escalation that an operator reviews, runs, a quarantine, and the statement that it was
        // applied: every submission is decided against what is kept, and the same statement again is recognized.
        EvidenceFixtures state = driver.evidence();
        driver.transactions(state.escalation("e-1", "wallet", "op-1")).ok();
        driver.transactions(state.pass(1, 0, "e-1")).ok();
        driver.transactions(state.pass(1, 0, "e-1")).ok();
        driver.transactions(state.pass(1, 3)).refused(409, "EVIDENCE_CONFLICT");
        driver.advance("RECONCILING").ok();
        driver.operator(state.review("e-2")).refused(400, "INVALID_EVIDENCE");
        driver.operator(state.review("e-1")).ok();
        driver.run(A, "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2").ok();
        driver.transactions(state.quarantine("finding-9")).refused(409, "QUARANTINE_WITHOUT_FINDING");
        driver.transactions(state.quarantine("finding-1")).ok();
        driver.transactions(state.quarantine("finding-1")).ok();
        driver.transactions(state.applied("finding-1")).ok();
        driver.transactions(state.applied("finding-2")).refused(409, "QUARANTINE_NOT_KEPT");
        driver.run(A, "run-2", 0, "DISCREPANCIES", "finding-2").ok();
        // Eligibility is read from the summary too, and what is still unresolved blocks it.
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.run(A, "run-3", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        // New evidence while the evidence is frozen unfreezes it, again without a statement being read.
        driver.run(A, "run-4", 0, "PASSED").ok();
        assertThat(driver.phase()).isEqualTo("RECONCILING");
        driver.advance("AWAITING_AUTHORIZATION").ok();

        // The one read that needs the statements is the one that is refused when they cannot be read: an authority is
        // shown the statements, because it recomputes the digest from them.
        assertThat(driver.binding().status()).isEqualTo(500);
        showTheStatements();
        AuthorizationFixtures.Draft technical = driver.approval(control.alice);
        AuthorizationFixtures.Draft financial = driver.approval(control.bob);
        hideTheStatements();
        // Approving and reopening need no statement either: the evidence is still complete and unchanged.
        driver.approve(technical.signedBy(control.technicalKey)).ok();
        driver.approve(financial.signedBy(control.financialKey)).ok();
        driver.reopen().ok();
        assertThat(driver.phase()).isEqualTo("OPEN");
    }

    @Test
    void aSummaryThatDisagreesWithItsStatementIsNeverShownToAnAuthority() {
        start("db_it_bounded_disagree");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        // A role that could write the summary and the statement apart: the owner lifts the append-only guard to do so.
        control.execute(
                "control_owner",
                "ALTER TABLE incident_evidence DISABLE TRIGGER incident_evidence_append_only",
                "UPDATE incident_evidence SET run_digest = repeat('f', 64) WHERE kind = 'RUN'",
                "ALTER TABLE incident_evidence ENABLE TRIGGER incident_evidence_append_only");
        // The evidence is frozen from the summary, but the authority is shown the statements and the document that
        // they give: the two differ, so nothing is shown.
        driver.advance("AWAITING_AUTHORIZATION").ok();
        driver.binding().refused(409, "EVIDENCE_INCOMPLETE");
    }

    @Test
    void withinTheLimitsTheSameEvidenceIsEligible() {
        start("db_it_bounded_within", "--EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE=2");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void aRunBeyondTheLimitOfItsScopeIsRefusedAuditedAndTheIncidentCanNeverBecomeEligible() {
        start("db_it_bounded_runs", "--EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE=2");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        String kept = count("incident_evidence");

        // The third run found something. It is refused, so the newest run that is kept is a passed one: without the
        // breach on record the incident would look eligible although a later run found a discrepancy.
        driver.run(A, "run-3", 0, "DISCREPANCIES", "finding-1").refused(409, "EVIDENCE_LIMIT");
        assertThat(count("incident_evidence")).isEqualTo(kept);
        assertThat(count("run_finding")).isEqualTo("0");
        assertThat(control.rows("SELECT limit_name || ' ' || scope FROM evidence_limit_breach"))
                .containsExactly("RUNS_PER_SCOPE " + A);
        assertThat(count("control_log WHERE kind = 'EVIDENCE_LIMIT'")).isEqualTo("1");
        assertThat(control.value("SELECT convert_from(body, 'UTF8') FROM control_log WHERE kind = 'EVIDENCE_LIMIT'"))
                .contains("limit=RUNS_PER_SCOPE\n")
                .contains("scope=" + A + "\n")
                .contains("incident=" + driver.incident + "\n");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_LIMIT");

        // Nothing makes it eligible again: not a run that is within the limit of another scope, not a passed run.
        driver.run(B, "run-1", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_LIMIT");
        driver.run(A, "run-4", 0, "PASSED").refused(409, "EVIDENCE_LIMIT");
        assertThat(count("control_log WHERE kind = 'EVIDENCE_LIMIT'")).isEqualTo("2");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_LIMIT");
        assertThat(driver.phase()).isEqualTo("RECONCILING");

        // A new incident starts clean.
        RecoveryDriver next = new RecoveryDriver(control);
        next.toReconciling(0);
        next.run(A, "run-1", 0, "PASSED").ok();
        next.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void theFindingsOfAnIncidentAreBounded() {
        start("db_it_bounded_findings", "--EBENYRA_RECOVERY_EVIDENCE_MAX_FINDINGS_PER_INCIDENT=4");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2").ok();
        driver.run(B, "run-1", 0, "DISCREPANCIES", "finding-3", "finding-4", "finding-5")
                .refused(409, "EVIDENCE_LIMIT");
        assertThat(control.rows("SELECT limit_name FROM evidence_limit_breach"))
                .containsExactly("FINDINGS_PER_INCIDENT");
        // Two more fit exactly.
        driver.run(B, "run-2", 0, "DISCREPANCIES", "finding-3", "finding-4").ok();
        assertThat(count("run_finding")).isEqualTo("4");
    }

    @Test
    void aFindingCanNotBeAddedToARunThatIsAlreadyCommitted() {
        start("db_it_bounded_late_finding");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "DISCREPANCIES", "finding-1").ok();
        String runKey = control.value("SELECT item_key FROM incident_evidence WHERE kind = 'RUN'");
        // The runtime role writes one more finding for the committed run, in a transaction of its own: the count that
        // the run states is no longer the count that is recorded, and the database refuses it.
        assertThatThrownBy(() -> control.execute(
                        "control_app",
                        "INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal) VALUES ('"
                                + driver.incident + "', '" + runKey + "', 'finding-late', 'KIND', '-')"))
                .hasStackTraceContaining(
                        "a finding is written with its run: the run " + runKey + " is already committed");
        assertThat(count("run_finding")).isEqualTo("1");
        driver.run(A, "run-2", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void theBytesOfAnIncidentAreBounded() {
        start("db_it_bounded_bytes", "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=" + 1_048_576);
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "DISCREPANCIES", findings(5000)).ok();
        long bytes = Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence"));
        assertThat(bytes).isBetween(500_000L, 1_048_576L);
        driver.run(B, "run-1", 0, "DISCREPANCIES", findings("other-", 5000)).refused(409, "EVIDENCE_LIMIT");
        assertThat(control.rows("SELECT limit_name FROM evidence_limit_breach")).containsExactly("BYTES_PER_INCIDENT");
        assertThat(Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence")))
                .isEqualTo(bytes);
    }

    @Test
    void twoSubmissionsThatRaceForTheLastOfALimitKeepExactlyOne() {
        start("db_it_bounded_race", "--EBENYRA_RECOVERY_EVIDENCE_MAX_FINDINGS_PER_INCIDENT=3");
        for (int round = 0; round < 3; round++) {
            driver = new RecoveryDriver(control);
            driver.toReconciling(0);
            long ticketA = driver.ticketSequence(A);
            long ticketB = driver.ticketSequence(B);
            byte[] first = driver.evidence().run(ticketA, A, "run-1", 0, "DISCREPANCIES", "finding-1", "finding-2");
            byte[] second = driver.evidence().run(ticketB, B, "run-1", 0, "DISCREPANCIES", "finding-3", "finding-4");
            CountDownLatch go = new CountDownLatch(1);
            CompletableFuture<ControlHarness.Answer> one = CompletableFuture.supplyAsync(() -> {
                await(go);
                return driver.reconciliation(first);
            });
            CompletableFuture<ControlHarness.Answer> other = CompletableFuture.supplyAsync(() -> {
                await(go);
                return driver.reconciliation(second);
            });
            go.countDown();
            List<ControlHarness.Answer> answers = List.of(one.join(), other.join());
            assertThat(answers.stream().filter(answer -> answer.status() == 200).count())
                    .as("round %s", round)
                    .isEqualTo(1);
            answers.stream()
                    .filter(answer -> answer.status() != 200)
                    .forEach(answer -> answer.refused(409, "EVIDENCE_LIMIT"));
            assertThat(control.value("SELECT sum(finding_count) FROM incident_evidence WHERE incident_id = '"
                            + driver.incident + "'"))
                    .isEqualTo("2");
        }
    }

    @Test
    void aStatementOfMoreThanAMebibyteIsRefusedWhereverItArrives() {
        start("db_it_bounded_oversized");
        driver.toReconciling(0);
        byte[] oversized = new byte[EvidenceLimits.MAX_STATEMENT_BYTES + 1];
        java.util.Arrays.fill(oversized, (byte) 'a');
        // Over HTTP a text that is far too large is refused before it is decoded; one that is a byte over the size is
        // refused when it is read, for its size; and a statement within the size that is not one is refused as
        // evidence.
        driver.transactions(new byte[3 * EvidenceLimits.MAX_STATEMENT_BYTES]).refused(400, "INVALID_REQUEST");
        driver.transactions(oversized).refused(400, "INVALID_EVIDENCE");
        driver.reconciliation(oversized).refused(400, "INVALID_EVIDENCE");
        driver.reconciliation(java.util.Arrays.copyOf(oversized, EvidenceLimits.MAX_STATEMENT_BYTES))
                .refused(400, "INVALID_EVIDENCE");
        // Behind the controller the use case refuses it as well.
        Actor reconciliation = new Actor() {
            @Override
            public String name() {
                return "reconciliation";
            }

            @Override
            public boolean has(String permission) {
                return true;
            }
        };
        assertThatThrownBy(() -> control.bean(EvidenceService.class).submit(driver.incident, oversized, reconciliation))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_EVIDENCE"));
        assertThat(count("incident_evidence WHERE kind = 'RUN'")).isEqualTo("0");
    }

    private static String[] findings(int count) {
        return findings("finding-", count);
    }

    private static String[] findings(String prefix, int count) {
        return IntStream.rangeClosed(1, count).mapToObj(n -> prefix + n).toArray(String[]::new);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** What one call allocated in the calling thread, and how long it took. */
    private record Measured(long allocatedBytes, long millis) {}

    private static Measured measure(Runnable work) {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        work.run();
        long allocated = threads.getCurrentThreadAllocatedBytes();
        long started = System.nanoTime();
        work.run();
        return new Measured(
                threads.getCurrentThreadAllocatedBytes() - allocated, (System.nanoTime() - started) / 1_000_000);
    }

    @Test
    void twentyRunsOfFiveThousandFindingsAreDecidedInBoundedTimeAndMemory() {
        start("db_it_bounded_large");
        driver.toReconciling(0);
        IncidentEvidence port = control.bean(IncidentEvidence.class);
        EvidenceItem quarantine = SubmittedEvidence.parse(driver.evidence().quarantine("finding-1"))
                .item();
        String[] findings = findings(5000);

        List<String> report = new ArrayList<>();
        long ingestStarted = System.nanoTime();
        driver.run(A, "run-1", 0, "DISCREPANCIES", findings).ok();
        long firstBytes = Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence"));
        Measured hotAtOne = measure(() -> hot(port, driver.incident, quarantine));
        Measured oldAtOne = measure(() -> port.statements(driver.incident));
        for (int n = 2; n <= 19; n++) {
            driver.run(A, "run-" + n, 0, "DISCREPANCIES", findings).ok();
        }
        long ingestMillis = (System.nanoTime() - ingestStarted) / 1_000_000;
        long totalBytes = Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence"));
        assertThat(count("run_finding")).isEqualTo("95000");

        Measured hotAtNineteen = measure(() -> hot(port, driver.incident, quarantine));
        Measured summary = measure(() -> port.summary(driver.incident));
        Measured oldAtNineteen = measure(() -> port.statements(driver.incident));

        // A quarantine of a finding that the 19 runs name, over HTTP, and the pass that completes the incident.
        long quarantineStarted = System.nanoTime();
        driver.transactions(driver.evidence().quarantine("finding-1")).ok();
        long quarantineMillis = (System.nanoTime() - quarantineStarted) / 1_000_000;
        driver.transactions(driver.evidence().applied("finding-1")).ok();
        long twentiethStarted = System.nanoTime();
        driver.run(A, "run-20", 0, "PASSED").ok();
        long twentiethMillis = (System.nanoTime() - twentiethStarted) / 1_000_000;
        long freezeStarted = System.nanoTime();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        long freezeMillis = (System.nanoTime() - freezeStarted) / 1_000_000;

        report.add("runs 1: statement bytes " + firstBytes + ", hot path allocated " + hotAtOne.allocatedBytes()
                + " B in "
                + hotAtOne.millis() + " ms, reading and parsing every statement allocated " + oldAtOne.allocatedBytes()
                + " B in " + oldAtOne.millis() + " ms");
        report.add("runs 19: statement bytes " + totalBytes + ", findings 95000, hot path allocated "
                + hotAtNineteen.allocatedBytes() + " B in " + hotAtNineteen.millis() + " ms, whole summary allocated "
                + summary.allocatedBytes() + " B in " + summary.millis() + " ms, reading and parsing every statement"
                + " allocated " + oldAtNineteen.allocatedBytes() + " B in " + oldAtNineteen.millis() + " ms");
        report.add("HTTP: 19 runs stated in " + ingestMillis + " ms, one quarantine " + quarantineMillis
                + " ms, the 20th run " + twentiethMillis + " ms, the freeze " + freezeMillis + " ms");
        report.forEach(line -> LOG.warn("MEASURED {}", line));

        // The hot path does not grow with the bytes that are kept; reading every statement does.
        assertThat(hotAtNineteen.allocatedBytes()).isLessThan(8L * 1024 * 1024);
        assertThat(summary.allocatedBytes()).isLessThan(8L * 1024 * 1024);
        assertThat(hotAtNineteen.allocatedBytes() * 10).isLessThan(oldAtNineteen.allocatedBytes());
        assertThat(oldAtNineteen.allocatedBytes()).isGreaterThan(totalBytes);
        assertThat(hotAtNineteen.millis()).isLessThan(2_000);
        assertThat(summary.millis()).isLessThan(2_000);

        // The 20th run is the last that the scope keeps, and the 21st is refused and ends the incident.
        driver.run(A, "run-21", 0, "PASSED").refused(409, "EVIDENCE_LIMIT");
        assertThat(count("incident_evidence WHERE kind = 'RUN'")).isEqualTo("20");
        // The ticket of the refused run was issued while the evidence was frozen, which unfroze it, and it stays
        // ineligible for good.
        assertThat(driver.phase()).isEqualTo("RECONCILING");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_LIMIT");
    }

    /** What a submission reads of what is already kept: whether it is, what it is compared with, and the limits. */
    private static void hot(IncidentEvidence port, java.util.UUID incident, EvidenceItem quarantine) {
        port.keptDigest(incident, quarantine);
        port.relevantTo(incident, quarantine);
        port.usage(incident, A);
    }
}
