package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.recoverycontrol.AuthorizationFixtures.Draft;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Run tickets (owner decision): issuing one while the incident awaits authorization returns it to reconciling and voids
 * the pending approvals, only the reconciliation credential may issue one, every request is serialized under the head
 * lock, an outstanding ticket blocks eligibility, and the tickets of a scope are bounded without ever bypassing
 * reconciliation. Every test has a database of its own.
 */
class TicketHardeningIT {

    private static final String A = EvidenceFixtures.SCOPE_A;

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

    private String count(String from) {
        return control.value("SELECT count(*) FROM " + from);
    }

    private ControlHarness.Answer ticketAs(String token, String scope) {
        String[] parts = scope.split("[.]", 2);
        return control.post(
                token, "/incidents/" + driver.incident + "/runs", Map.of("tenantId", parts[0], "bookId", parts[1]));
    }

    private List<String> ticketEntries() {
        return control.rows(
                "SELECT convert_from(body, 'UTF8') FROM control_log WHERE kind = 'RUN_TICKET' ORDER BY seq");
    }

    @Test
    void onlyTheReconciliationCredentialMayIssueATicketAndAStreamOfOtherRequestsChangesNothing() {
        start("db_it_ticket_actors");
        driver.toReconciling(0);
        String logBefore = count("control_log");
        // The services that hold the evidence permission too, every other credential, and one that does not exist.
        for (String token : List.of(
                ControlCluster.serviceToken("transactions"),
                ControlCluster.serviceToken("wallet"),
                ControlCluster.serviceToken("ledger"),
                ControlCluster.RECOVERY_OPERATOR,
                ControlCluster.APPROVAL_SUBMITTER,
                ControlCluster.TRUST_OPERATOR,
                "synthetic-unknown-token")) {
            for (int repeat = 0; repeat < 5; repeat++) {
                assertThat(ticketAs(token, A).status()).as(token).isIn(401, 403);
            }
        }
        // Refused before anything is read or written: no ticket, no log entry, no refusal row, and the lock is free.
        assertThat(count("run_ticket")).isEqualTo("0");
        assertThat(count("control_log")).isEqualTo(logBefore);
        assertThat(count("run_ticket_refusal")).isEqualTo("0");
        assertThat(driver.ticketSequence(A)).isEqualTo(1);
    }

    @Test
    void aTicketIsIssuedOnlyWhileTheIncidentReconcilesOrAwaits() {
        start("db_it_ticket_phases");
        driver.toReasserting(0);
        driver.ticket(A).refused(409, "RECOVERY_PHASE_BLOCKED");
        driver.transactions(driver.evidence().pass(1, 0)).ok();
        driver.advance("RECONCILING").ok();
        assertThat(driver.ticketSequence(A)).isEqualTo(1);
        driver.reconciliation(driver.evidence().run(1, A, "run-1", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(driver.ticketSequence(A)).isEqualTo(2);
        driver.reconciliation(driver.evidence().run(2, A, "run-2", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        driver.approveBoth();
        driver.reopen().ok();
        // Open: the recovery is over for this incident, and a ticket is refused as well.
        driver.ticket(A).refused(409, "RECOVERY_PHASE_BLOCKED");
        assertThat(count("run_ticket")).isEqualTo("2");
    }

    @Test
    void theLogSaysWhyATicketWasIssuedAndWhichOneItSupersededAndAnAwaitingIncidentIsVoidedWithAuditEvidence() {
        start("db_it_ticket_reasons");
        driver.toReconciling(0);
        assertThat(driver.ticketSequence(A)).isEqualTo(1);
        // The first run crashed. The next ticket supersedes it: the lost ticket never counts as resolved.
        assertThat(driver.ticketSequence(A)).isEqualTo(2);
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.reconciliation(driver.evidence().run(2, A, "run-2", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();

        Draft technical = driver.approval(control.alice);
        Draft financial = driver.approval(control.bob);
        driver.approve(technical.signedBy(control.technicalKey)).ok();
        driver.approve(financial.signedBy(control.financialKey)).ok();
        assertThat(count("approval WHERE state = 'PENDING'")).isEqualTo("2");

        // A ticket while the authorities are asked: back to reconciling, both approvals void, each with an entry.
        assertThat(driver.ticketSequence(A)).isEqualTo(3);
        assertThat(driver.phase()).isEqualTo("RECONCILING");
        assertThat(control.rows(
                        "SELECT concat_ws(' ', principal_id, state, void_reason) FROM approval ORDER BY log_seq"))
                .containsExactly("alice VOID RUN_TICKET_ISSUED", "bob VOID RUN_TICKET_ISSUED");
        assertThat(control.rows("SELECT convert_from(body, 'UTF8') FROM control_log WHERE kind = 'APPROVAL_VOIDED'"))
                .hasSize(2)
                .allSatisfy(entry -> assertThat(entry)
                        .contains("incident=" + driver.incident + "\n")
                        .contains("reason=RUN_TICKET_ISSUED\n"));
        // The voided approvals are entered before the head moves, in the transaction of the ticket.
        assertThat(count("control_log WHERE kind = 'APPROVAL_VOIDED' AND seq > (SELECT seq FROM control_log"
                        + " WHERE kind = 'RUN_TICKET' ORDER BY seq DESC LIMIT 1)"))
                .isEqualTo("2");

        List<String> entries = ticketEntries();
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0))
                .contains("run-sequence=1\n")
                .contains("reason=NEW_RUN\n")
                .contains("supersedes=-\n");
        assertThat(entries.get(1))
                .contains("run-sequence=2\n")
                .contains("reason=SUPERSEDES_OUTSTANDING\n")
                .contains("supersedes=1\n");
        assertThat(entries.get(2))
                .contains("run-sequence=3\n")
                .contains("reason=SUPERSEDES_AWAITING\n")
                .contains("supersedes=-\n")
                .contains("scope=" + A + "\n")
                .contains("incident=" + driver.incident + "\n");
    }

    @Test
    void anApprovalGivenBeforeATicketCanNeverReopenTheEnvironmentAgain() {
        start("db_it_ticket_stale");
        driver.toAwaiting();
        Draft technical = driver.approval(control.alice);
        Draft financial = driver.approval(control.bob);
        driver.approve(technical.signedBy(control.technicalKey)).ok();
        driver.approve(financial.signedBy(control.financialKey)).ok();

        driver.ticket(A).ok();
        // Outstanding: nothing reopens, and the same signed approvals are not accepted again while it is.
        driver.reopen().refused(409, "EVIDENCE_INCOMPLETE");
        driver.approve(technical.signedBy(control.technicalKey)).refused(409, "EVIDENCE_INCOMPLETE");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");

        // The run is kept under the ticket and the evidence is frozen again, with another head and another digest.
        driver.reconciliation(driver.evidence().run(2, A, "run-2", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        // The old approvals were voided, so none stands, and signing the old statement again is refused.
        assertThat(count("approval WHERE state = 'PENDING'")).isEqualTo("0");
        // The same signed statement is a replay of a nonce that was used, and a fresh nonce on the old statement states
        // evidence that is no longer the evidence of the incident: neither is accepted.
        driver.approve(technical.signedBy(control.technicalKey)).refused(409, "APPROVAL_REPLAYED");
        driver.approve(financial.signedBy(control.financialKey)).refused(409, "APPROVAL_REPLAYED");
        driver.approve(technical.with("nonce", AuthorizationFixtures.nonce()).signedBy(control.technicalKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(financial.with("nonce", AuthorizationFixtures.nonce()).signedBy(control.financialKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        // No approval stands for the new evidence: the reopening needs one of each role and finds none.
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertThat(driver.phase()).isEqualTo("AWAITING_AUTHORIZATION");
        assertThat(count("approval WHERE state = 'CONSUMED'")).isEqualTo("0");

        // Only a fresh decision on the new evidence opens it.
        driver.approveBoth();
        driver.reopen().ok();
        assertThat(driver.phase()).isEqualTo("OPEN");
    }

    @Test
    void ticketRequestsAreSerializedUnderTheHeadLockAndTheCapHoldsUnderConcurrency() throws Exception {
        start("db_it_ticket_serial");
        driver.toReconciling(0);
        int requests = 12;
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<ControlHarness.Answer>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int n = 0; n < requests; n++) {
                answers.add(CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                go.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(e);
                            }
                            return driver.ticket(A);
                        },
                        pool));
            }
            go.countDown();
            List<ControlHarness.Answer> all =
                    answers.stream().map(CompletableFuture::join).toList();
            List<Long> issued = all.stream()
                    .filter(answer -> answer.status() == 200)
                    .map(answer -> answer.number("runSequence"))
                    .sorted()
                    .toList();
            // Exactly the cap of outstanding tickets, numbered without a gap or a duplicate; the others are refused.
            assertThat(issued).containsExactly(1L, 2L, 3L, 4L, 5L);
            all.stream()
                    .filter(answer -> answer.status() != 200)
                    .forEach(answer -> answer.refused(409, "RUN_TICKET_LIMIT"));
            assertThat(all.stream().filter(answer -> answer.status() != 200).count())
                    .isEqualTo(requests - 5);
        }
        assertThat(control.rows("SELECT run_sequence::text FROM run_ticket ORDER BY run_sequence"))
                .containsExactly("1", "2", "3", "4", "5");
        // Refused at one instant: the log has one entry for the scope, not one per request.
        assertThat(count("control_log WHERE kind = 'RUN_TICKET_REFUSED'")).isEqualTo("1");
        assertThat(count("run_ticket_refusal")).isEqualTo("1");
    }

    @Test
    void anOutstandingTicketBlocksEligibilityTheCapRefusesAndAKeptRunUnderTheNewestTicketEndsTheWait() {
        start("db_it_ticket_cap");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        // A run crashes five times: five tickets above the newest kept run, none of them ever counts as resolved.
        for (int n = 3; n <= 7; n++) {
            assertThat(driver.ticketSequence(A)).isEqualTo(n);
            driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        }
        long entriesBefore = Long.parseLong(count("control_log"));
        ControlHarness.Answer refused = driver.ticket(A);
        refused.refused(409, "RUN_TICKET_LIMIT");
        assertThat(refused.text("message")).contains("keep a run under the newest ticket, 7");
        assertThat(count("run_ticket")).isEqualTo("7");
        // The refusal made nothing eligible and unfroze nothing: the incident is as it was, plus one log entry.
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(driver.phase()).isEqualTo("RECONCILING");
        assertThat(Long.parseLong(count("control_log"))).isEqualTo(entriesBefore + 1);

        // The run that crashed is stated again under the newest ticket, which is still the highest: no new ticket
        // needed.
        driver.reconciliation(driver.evidence().run(7, A, "run-7", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        // A run kept resolves the outstanding ones: the next ticket is allowed again.
        assertThat(driver.ticketSequence(A)).isEqualTo(8);
        assertThat(driver.phase()).isEqualTo("RECONCILING");
        // A superseded ticket is never kept, whatever order the statements arrive in.
        driver.reconciliation(driver.evidence().run(5, A, "run-5", 0, "PASSED")).refused(409, "RUN_SUPERSEDED");
    }

    @Test
    void theRefusalIsEnteredInTheControlLogOncePerQuarterOfAnHourAndPerScope() {
        start("db_it_ticket_refusal_log");
        driver.toReconciling(0);
        for (int n = 1; n <= 5; n++) {
            driver.ticket(A).ok();
        }
        for (int n = 0; n < 4; n++) {
            driver.ticket(A).refused(409, "RUN_TICKET_LIMIT");
        }
        assertThat(count("control_log WHERE kind = 'RUN_TICKET_REFUSED'")).isEqualTo("1");
        assertThat(control.value(
                        "SELECT convert_from(body, 'UTF8') FROM control_log WHERE kind = 'RUN_TICKET_REFUSED'"))
                .contains("incident=" + driver.incident + "\n")
                .contains("scope=" + A + "\n")
                .contains("limit=OUTSTANDING_TICKETS\n")
                .contains("highest-ticket=5\n");
        // Just under the interval nothing is entered; at the interval one is.
        control.clock.advance(Duration.ofMinutes(15).minusSeconds(1));
        driver.ticket(A).refused(409, "RUN_TICKET_LIMIT");
        assertThat(count("control_log WHERE kind = 'RUN_TICKET_REFUSED'")).isEqualTo("1");
        control.clock.advance(Duration.ofSeconds(1));
        driver.ticket(A).refused(409, "RUN_TICKET_LIMIT");
        assertThat(count("control_log WHERE kind = 'RUN_TICKET_REFUSED'")).isEqualTo("2");
        assertThat(count("run_ticket_refusal")).isEqualTo("2");
        // The refusal rows are append only for the runtime role and for the owner.
        assertThatThrownBy(() -> control.execute("control_app", "DELETE FROM run_ticket_refusal"))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> control.execute("control_owner", "DELETE FROM run_ticket_refusal"))
                .hasStackTraceContaining("append-only");
    }

    @Test
    void theTotalOfTicketsOfAScopeHasAHardCeilingThatNeverMakesTheIncidentEligibleByItself() {
        start(
                "db_it_ticket_total",
                "--EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE=2",
                "--EBENYRA_RECOVERY_TICKETS_MAX_PER_SCOPE=4");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        driver.run(A, "run-3", 0, "PASSED").ok();
        // The fourth and last ticket is taken and not kept.
        assertThat(driver.ticketSequence(A)).isEqualTo(4);
        driver.ticket(A).refused(409, "RUN_TICKET_LIMIT");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        // The run that holds the last ticket can still be kept: that is the only way on, and it is reconciliation's.
        driver.reconciliation(driver.evidence().run(4, A, "run-4", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        // Beyond the ceiling the scope takes no ticket, and another scope has its own.
        driver.ticket(A).refused(409, "RUN_TICKET_LIMIT");
        assertThat(driver.phase()).isEqualTo("AWAITING_AUTHORIZATION");
        assertThat(driver.ticketSequence(EvidenceFixtures.SCOPE_B)).isEqualTo(1);
        assertThat(count("run_ticket_refusal")).isEqualTo("1");
    }

    @Test
    void theDatabaseRefusesTheTicketsThatTheApplicationWouldAlreadyHaveRefused() {
        start("db_it_ticket_trigger");
        driver.toReconciling(0);
        for (int n = 1; n <= 5; n++) {
            driver.ticket(A).ok();
        }
        // Around the application, as the runtime role: the sixth outstanding ticket is refused by the trigger.
        assertThatThrownBy(() -> control.execute(
                        "control_app",
                        "INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq) VALUES ('" + driver.incident
                                + "', '" + A + "', 6, 1)"))
                .hasStackTraceContaining("outstanding tickets of one scope");
        assertThat(count("run_ticket")).isEqualTo("5");
    }

    @Test
    void aConfigurationThatCouldSwitchAProtectionOffStopsTheStart() {
        for (String setting : List.of(
                "--EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE=0",
                "--EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE=-1",
                "--EBENYRA_RECOVERY_TICKETS_MAX_OUTSTANDING_PER_SCOPE=21",
                "--EBENYRA_RECOVERY_TICKETS_MAX_PER_SCOPE=501",
                "--EBENYRA_RECOVERY_TICKETS_MAX_PER_SCOPE=0",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE=0",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE=101",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=1048575",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=268435457",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_BYTES_PER_INCIDENT=9223372036854775807",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_FINDINGS_PER_INCIDENT=0",
                "--EBENYRA_RECOVERY_EVIDENCE_MAX_FINDINGS_PER_INCIDENT=1000001")) {
            assertThatThrownBy(() -> new ControlHarness(
                            "db_it_ticket_config", new ControlHarness.Options(true, false, List.of(setting))))
                    .as(setting)
                    .hasStackTraceContaining("limit");
        }
    }
}
