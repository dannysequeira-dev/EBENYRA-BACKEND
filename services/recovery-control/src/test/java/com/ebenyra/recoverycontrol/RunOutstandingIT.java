package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Review finding M1: a run ticket above the newest kept run of its scope is a run that began and is not kept, and the
 * incident is not eligible while it stands, whatever stopped the run from being kept. Every test has a database of its
 * own.
 */
class RunOutstandingIT {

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

    @Test
    void scenarioA_aTicketAfterTheFreezeUnfreezesAndVoidsTheApprovalsSoTheOldAuthorizationReopensNothing() {
        start("db_it_outstanding_after_freeze");
        driver.toAwaiting();
        driver.approveBoth();
        assertThat(control.value("SELECT count(*) FROM approval WHERE state = 'PENDING'"))
                .isEqualTo("2");

        // Reconciliation begins another run of the scope while the authorities are asked: the evidence they were shown
        // no longer covers what there is.
        driver.ticket(A).ok();
        assertThat(driver.phase()).isEqualTo("RECONCILING");
        assertThat(control.value("SELECT count(*) FROM approval WHERE state = 'PENDING'"))
                .isEqualTo("0");
        driver.reopen().refused(409, "EVIDENCE_INCOMPLETE");
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");

        // Only the run that holds the ticket ends it, and then the authorities decide again.
        driver.reconciliation(driver.evidence().run(2, A, "run-2", 0, "PASSED")).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        driver.approveBoth();
        driver.reopen().ok();
        assertThat(driver.phase()).isEqualTo("OPEN");
    }

    @Test
    void scenarioA_aTicketThatTheApplicationNeverSawIsStillCaughtAtTheReopen() {
        start("db_it_outstanding_reopen");
        driver.toAwaiting();
        driver.approveBoth();
        // A ticket written around the application, while the evidence is frozen and approved.
        control.execute(
                "control_app",
                "INSERT INTO run_ticket (incident_id, scope, run_sequence, log_seq) VALUES ('" + driver.incident
                        + "', '" + A + "', 2, 1)");
        driver.reopen().refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(driver.phase()).isEqualTo("AWAITING_AUTHORIZATION");
    }

    @Test
    void scenarioB_aRunRefusedOverTheLimitKeepsTheIncidentIneligibleEvenWhenTheBreachCanNotBeWritten() {
        start("db_it_outstanding_breach", "--EBENYRA_RECOVERY_EVIDENCE_MAX_RUNS_PER_SCOPE=2");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        driver.run(A, "run-2", 0, "PASSED").ok();
        // The runtime role can not write the record of a breach: the refusal is rolled back and nothing is recorded.
        control.execute("control_owner", "REVOKE INSERT ON evidence_limit_breach FROM control_app");

        // The third run found something and is refused over the limit, and its breach does not reach the database.
        ControlHarness.Answer refused = driver.run(A, "run-3", 0, "DISCREPANCIES", "finding-1");
        assertThat(refused.status()).as(String.valueOf(refused.body())).isGreaterThanOrEqualTo(500);
        assertThat(control.value("SELECT count(*) FROM evidence_limit_breach")).isEqualTo("0");
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'EVIDENCE_LIMIT'"))
                .isEqualTo("0");

        // Without the breach on record the newest kept run is a passed one, yet the ticket of the refused run stands.
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(driver.phase()).isEqualTo("RECONCILING");
    }

    @Test
    void scenarioC_aRunThatCrashedAfterItsTicketKeepsTheIncidentIneligibleUntilARunIsKept() {
        start("db_it_outstanding_crash");
        driver.toReconciling(0);
        driver.run(A, "run-1", 0, "PASSED").ok();
        driver.run(B, "run-1", 0, "PASSED").ok();
        // Reconciliation took a ticket and crashed before it stated anything.
        assertThat(driver.ticketSequence(B)).isEqualTo(2);
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(driver.phase()).isEqualTo("RECONCILING");

        // A ticket after the crash supersedes the lost one, and its run ends the wait.
        driver.reconciliation(driver.evidence().run(driver.ticketSequence(B), B, "run-3", 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }
}
