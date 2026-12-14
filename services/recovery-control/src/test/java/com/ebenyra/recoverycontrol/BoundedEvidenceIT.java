package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.EvidenceService;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.config.RecoveryControlProperties;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceLimits;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import com.ebenyra.recoverycontrol.domain.TicketLimits;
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
        // the run states is no longer the count that is recorded, and the database refuses it, in the slot after the
        // last one and in the slot that is taken.
        String late = "INSERT INTO run_finding (incident_id, run_key, finding_id, finding_kind, proposal, ordinal)"
                + " VALUES ('" + driver.incident + "', '" + runKey + "', 'finding-late', 'KIND', '-', ";
        assertThatThrownBy(() -> control.execute("control_app", late + "2)"))
                .hasStackTraceContaining("the run " + runKey + " states 1 findings and has no slot 2");
        assertThatThrownBy(() -> control.execute("control_app", late + "1)"))
                .hasStackTraceContaining("run_finding_slot");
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

    // ---- Limits that the runtime role cannot change, and what happens when one is reached ----

    private String limitsRow() {
        return control.value("SELECT concat_ws(' ', max_runs_per_scope, max_bytes_per_incident,"
                + " max_findings_per_incident, max_outstanding_tickets, max_tickets_per_scope) FROM recovery_limits");
    }

    private String applied() {
        RecoveryControlProperties settings = control.bean(RecoveryControlProperties.class);
        EvidenceLimits evidence = settings.evidenceLimits();
        TicketLimits tickets = settings.ticketLimits();
        return String.join(
                " ",
                Long.toString(evidence.maxRunsPerScope()),
                Long.toString(evidence.maxBytesPerIncident()),
                Long.toString(evidence.maxFindingsPerIncident()),
                Long.toString(tickets.maxOutstandingPerScope()),
                Long.toString(tickets.maxPerScope()));
    }

    @Test
    void theLimitsOfTheDatabaseAreTheLimitsOfTheApplicationAtEveryStartAndTheCeilingsAreTheSame() {
        start("db_it_bounded_consistent");
        // The defaults that the owner approved, in the application and in the table.
        assertThat(applied()).isEqualTo("20 67108864 200000 5 100");
        assertThat(limitsRow()).isEqualTo(applied());

        // Another configuration is written by the owner role when the service starts, and the table follows it back.
        control.restart(new ControlHarness.Options(
                true,
                false,
                List.of(
                        "--EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE=3",
                        "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=2097152",
                        "--EBENYRA_RECOVERY_EVIDENCE_MAX_FINDINGS_PER_INCIDENT=77",
                        "--EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE=2",
                        "--EBENYRA_RECOVERY_TICKETS_MAX_PER_SCOPE=9")));
        assertThat(applied()).isEqualTo("3 2097152 77 2 9");
        assertThat(limitsRow()).isEqualTo("3 2097152 77 2 9");
        control.restart(ControlHarness.Options.DEFAULT);
        assertThat(limitsRow()).isEqualTo("20 67108864 200000 5 100");

        // The hard ceilings of the application are the ceilings of the table: the owner can state each exactly, and not
        // one more.
        String set = "UPDATE recovery_limits SET ";
        control.execute(
                "control_owner",
                set + "max_runs_per_scope = " + EvidenceLimits.CEILING_RUNS_PER_SCOPE + ", max_bytes_per_incident = "
                        + EvidenceLimits.CEILING_BYTES_PER_INCIDENT + ", max_findings_per_incident = "
                        + EvidenceLimits.CEILING_FINDINGS_PER_INCIDENT + ", max_outstanding_tickets = "
                        + TicketLimits.CEILING_OUTSTANDING_PER_SCOPE + ", max_tickets_per_scope = "
                        + TicketLimits.CEILING_PER_SCOPE);
        for (String above : List.of(
                "max_runs_per_scope = " + (EvidenceLimits.CEILING_RUNS_PER_SCOPE + 1),
                "max_bytes_per_incident = " + (EvidenceLimits.CEILING_BYTES_PER_INCIDENT + 1),
                "max_findings_per_incident = " + (EvidenceLimits.CEILING_FINDINGS_PER_INCIDENT + 1),
                "max_outstanding_tickets = " + (TicketLimits.CEILING_OUTSTANDING_PER_SCOPE + 1),
                "max_tickets_per_scope = " + (TicketLimits.CEILING_PER_SCOPE + 1))) {
            assertThatThrownBy(() -> control.execute("control_owner", set + above))
                    .as(above)
                    .hasStackTraceContaining("violates check constraint");
        }
        // The same bounds, from the side of the application: the limits record refuses what the table would.
        assertThatThrownBy(() -> new EvidenceLimits(EvidenceLimits.CEILING_RUNS_PER_SCOPE + 1, 1_048_576, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceLimits(1, EvidenceLimits.CEILING_BYTES_PER_INCIDENT + 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceLimits(1, 1_048_576, EvidenceLimits.CEILING_FINDINGS_PER_INCIDENT + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(TicketLimits.CEILING_OUTSTANDING_PER_SCOPE + 1, 500))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(1, TicketLimits.CEILING_PER_SCOPE + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theControlLogCopyOfTheStatementsIsBoundedByTheSameBytesAndARefusalCopiesNothing() {
        start("db_it_bounded_log_copy", "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=" + 1_048_576);
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "DISCREPANCIES", findings(7000)).ok();
        long evidenceBytes = Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence"));
        // Every statement is in the control log once, whole: the log holds exactly the bytes that the limit counts.
        assertThat(control.value("SELECT sum(octet_length(body)) FROM control_log WHERE kind = 'EVIDENCE_KEPT'"))
                .isEqualTo(Long.toString(evidenceBytes));
        long copies = Long.parseLong(count("control_log WHERE kind = 'EVIDENCE_KEPT'"));
        assertThat(copies).isEqualTo(Long.parseLong(count("incident_evidence")));
        // The same statement again keeps nothing and copies nothing.
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        assertThat(count("control_log WHERE kind = 'EVIDENCE_KEPT'")).isEqualTo(Long.toString(copies));

        // A submission over the limit is not kept, and its refusal is a small entry with a digest and no statement.
        driver.run(B, "run-1", 0, "DISCREPANCIES", findings("other-", 7000)).refused(409, "EVIDENCE_LIMIT");
        assertThat(count("control_log WHERE kind = 'EVIDENCE_KEPT'")).isEqualTo(Long.toString(copies));
        assertThat(Long.parseLong(
                        control.value("SELECT max(octet_length(body)) FROM control_log WHERE kind = 'EVIDENCE_LIMIT'")))
                .isLessThan(1024);
        // The log copy does not count in the limit: the limit is the bytes of the evidence, and the log holds the same
        // number again, so the storage of an incident is at most twice the limit plus its small entries.
        assertThat(evidenceBytes).isLessThanOrEqualTo(1_048_576L);
    }

    /** Decodes every statement of a binding, and checks that its Base64 is exactly that of its bytes. */
    private static long decodedBytes(ControlHarness.Answer binding) {
        long bytes = 0;
        for (var item : binding.body().get("items")) {
            String text = item.get("statement").asString();
            int decoded = java.util.Base64.getDecoder().decode(text).length;
            assertThat(text.length()).isEqualTo(4 * ((decoded + 2) / 3));
            bytes += decoded;
        }
        return bytes;
    }

    @Test
    void theBindingOfAnIncidentAtItsCapIsServedWithinTheBound() {
        start("db_it_bounded_binding", "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=" + 1_048_576);
        driver.toReconciling(0);
        // Most of the cap in one incident: one run of many findings, then the run that passes.
        driver.run(A, "run-1", 0, "DISCREPANCIES", findings(7000)).ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        long kept = Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence"));
        assertThat(kept).isBetween(500_000L, 1_048_576L);
        driver.advance("AWAITING_AUTHORIZATION").ok();

        ControlHarness.Answer binding = driver.binding().ok();
        // The response holds exactly the kept bytes, in Base64: a third more, and a document of a few hundred bytes for
        // each run. Nothing grows beyond what the limit lets an incident keep.
        assertThat(decodedBytes(binding)).isEqualTo(kept);
        assertThat(binding.body().get("items").size()).isEqualTo(Integer.parseInt(count("incident_evidence")));
        assertThat(binding.body().get("evidenceDocument").asString().length()).isLessThan(16 * 1024);
    }

    @Test
    void aBindingIsRefusedNeverCutShortWhenTheLimitWasLoweredBelowWhatIsKeptAndNothingIsDeleted() {
        start("db_it_bounded_binding_lowered");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "DISCREPANCIES", findings(7000)).ok();
        driver.run(B, "run-1", 0, "DISCREPANCIES", findings("other-", 7000)).ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        driver.run(B, "run-2", 0, "PASSED").ok();
        long kept = Long.parseLong(control.value("SELECT sum(body_bytes) FROM incident_evidence"));
        assertThat(kept).isGreaterThan(1_048_576L);
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(decodedBytes(driver.binding().ok())).isEqualTo(kept);

        // An operator lowers the limit to its smallest value and restarts: more is kept than the limit allows.
        control.restart(new ControlHarness.Options(
                true, false, List.of("--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=" + 1_048_576)));
        assertThat(limitsRow()).startsWith("20 1048576 ");
        driver.binding().refused(409, "BINDING_TOO_LARGE");
        // New evidence is refused too, and nothing that was kept is deleted or changed.
        driver.run(A, "run-3", 0, "PASSED").refused(409, "EVIDENCE_LIMIT");
        assertThat(control.value("SELECT sum(body_bytes) FROM incident_evidence"))
                .isEqualTo(Long.toString(kept));
        // The incident stays what it was: it can be authorized no further, and a new incident starts clean.
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_LIMIT");
        RecoveryDriver next = new RecoveryDriver(control);
        next.toReconciling(0);
        next.run(A, "run-1", 0, "PASSED").ok();
        next.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(decodedBytes(next.binding().ok())).isLessThan(1_048_576L);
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
