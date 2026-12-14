package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The signed state that a service leases. The verification is the shared one that a service will
 * use; no service uses it yet.
 */
class LeaseIT {

    private ControlHarness control;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_lease");
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private record Issued(String challenge, String statement, String signature) {

        LeaseStatement verify(String stateKey, String answered, long floor, long gateEpoch) {
            return LeaseStatement.verified(
                    statement,
                    signature,
                    new LeaseStatement.Expected(
                            TrustFixtures.ENVIRONMENT,
                            TrustFixtures.DEPLOYMENT,
                            "wallet",
                            answered,
                            stateKey,
                            floor,
                            gateEpoch));
        }
    }

    private static Issued issued(RecoveryDriver driver, long gateEpoch, String gatePhase, long watermark) {
        String challenge = RecoveryDriver.challenge();
        ControlHarness.Answer answer = driver.lease("wallet", challenge, gateEpoch, gatePhase, watermark)
                .ok();
        return new Issued(challenge, answer.text("statement"), answer.text("signature"));
    }

    private static void assertRefusedByClient(String code, Runnable verification) {
        assertThatThrownBy(verification::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void leaseEchoesChallenge() {
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        Instant before = control.clock.now().minusMillis(1);

        Issued first = issued(driver, 0, "FENCED", 7);
        LeaseStatement lease = first.verify(control.statePublicKey(), first.challenge(), 0, 0);

        assertThat(lease.challenge()).isEqualTo(first.challenge());
        assertThat(lease.service()).isEqualTo("wallet");
        assertThat(Instant.parse(lease.issuedAt())).isBetween(before, control.clock.now());
        assertThat(lease.leaseTtlMillis()).isEqualTo(10_000);
        assertThat(List.of(lease.phase(), lease.incident(), lease.authorization()))
                .containsExactly("LEGACY", "-", "-");
        assertThat(lease.intake()).isFalse();
        assertThat(lease.epoch()).isZero();
        assertThat(lease.trustVersion()).isEqualTo(1);
        // A closed gate counts for no floor, and the floor says which epoch it belongs to.
        assertThat(lease.watermarkFloor()).isZero();
        assertThat(lease.watermarkEpoch()).isEqualTo(lease.epoch());
        assertThat(lease.controlHead())
                .isEqualTo(control.value(
                        "SELECT concat(seq, ':', entry_digest) FROM control_log" + " ORDER BY seq DESC LIMIT 1"));

        Issued second = issued(driver, 0, "FENCED", 3);
        LeaseStatement later = second.verify(control.statePublicKey(), second.challenge(), 0, 0);
        assertThat(later.watermarkFloor()).isZero();
        // An earlier answer is no answer to a later challenge.
        assertRefusedByClient(
                "RECOVERY_FENCE_UNAVAILABLE", () -> first.verify(control.statePublicKey(), second.challenge(), 0, 0));
    }

    @Test
    void aRestoredServiceStartsAFloorOfItsOwnInTheNewEpoch() {
        control.registerTrust();
        RecoveryDriver first = new RecoveryDriver(control);
        first.toOpen();
        assertThat(first.leased("wallet", 1, "OPEN", 100).watermarkFloor()).isEqualTo(100);
        // Never lower within the epoch (a report below it is a regression: WatermarkRegressionIT).
        LeaseStatement same = first.leased("wallet", 1, "OPEN", 100);
        assertThat(same.watermarkFloor()).isEqualTo(100);
        assertThat(same.watermarkEpoch()).isEqualTo(1);

        RecoveryDriver second = new RecoveryDriver(control);
        second.toOpen();
        // A report of the earlier epoch, however high, raises nothing in the new one.
        LeaseStatement stale = second.leased("wallet", 1, "OPEN", 900);
        assertThat(stale.epoch()).isEqualTo(2);
        assertThat(stale.watermarkEpoch()).isEqualTo(2);
        assertThat(stale.watermarkFloor()).isZero();
        // The restored counter is below the earlier floor and starts its own.
        assertThat(second.leased("wallet", 2, "OPEN", 40).watermarkFloor()).isEqualTo(40);
        assertThat(second.leased("wallet", 1, "OPEN", 900).watermarkFloor()).isEqualTo(40);
        assertThat(second.leased("wallet", 2, "OPEN", 40).watermarkFloor()).isEqualTo(40);
        assertThat(control.rows("SELECT concat(floor_epoch, ' ', max_seen) FROM service_watermark"
                        + " WHERE service = 'wallet' ORDER BY floor_epoch"))
                .containsExactly("1 100", "2 40");
    }

    @Test
    void aWatermarkFromAnEpochOtherThanTheSignedOneIsRefusedByTheClient() {
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        Issued lease = issued(driver, 0, "FENCED", 1);
        String forged = Base64.getEncoder()
                .encodeToString(ControlHarness.utf8(lease.statement())
                        .replace("watermark-epoch=0", "watermark-epoch=7")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // Signed by the state key, so only the epoch check can refuse it.
        String signature = control.stateKey(Base64.getDecoder().decode(forged));
        assertRefusedByClient(
                "RECOVERY_FENCE_UNAVAILABLE",
                () -> new Issued(lease.challenge(), forged, signature)
                        .verify(control.statePublicKey(), lease.challenge(), 0, 0));
    }

    @Test
    void leaseBelowFloorRefusedByClient() {
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        driver.initiate();
        Issued lease = issued(driver, 1, "FENCED", 1);
        String key = control.statePublicKey();

        assertThat(lease.verify(key, lease.challenge(), 1, 1).epoch()).isEqualTo(1);
        // Below the floor of deployment configuration, or below the gate of the service.
        assertRefusedByClient("CONTROL_PLANE_BEHIND", () -> lease.verify(key, lease.challenge(), 2, 1));
        assertRefusedByClient("CONTROL_PLANE_BEHIND", () -> lease.verify(key, lease.challenge(), 0, 2));
    }

    @Test
    void aStatementThatTheStateKeyDidNotSignIsRefusedByTheClient() {
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        Issued lease = issued(driver, 0, "FENCED", 1);
        String key = control.statePublicKey();

        assertRefusedByClient(
                "RECOVERY_FENCE_UNAVAILABLE",
                () -> lease.verify(TrustFixtures.signer().publicKey(), lease.challenge(), 0, 0));
        String forged = Base64.getEncoder()
                .encodeToString(ControlHarness.utf8(lease.statement())
                        .replace("phase=LEGACY", "phase=OPEN")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertRefusedByClient(
                "RECOVERY_FENCE_UNAVAILABLE",
                () -> new Issued(lease.challenge(), forged, lease.signature()).verify(key, lease.challenge(), 0, 0));
        // Signed by another key altogether.
        String foreign = control.technicalKey.sign(Base64.getDecoder().decode(lease.statement()));
        assertRefusedByClient(
                "RECOVERY_FENCE_UNAVAILABLE",
                () -> new Issued(lease.challenge(), lease.statement(), foreign).verify(key, lease.challenge(), 0, 0));
    }

    @Test
    void aServiceAsksOnlyForItself() {
        control.registerTrust();
        String challenge = RecoveryDriver.challenge();
        java.util.Map<String, Object> asLedger = java.util.Map.of(
                "service", "ledger", "challenge", challenge, "gateEpoch", 0, "gatePhase", "FENCED", "watermark", 1);

        control.post(ControlCluster.serviceToken("wallet"), "/leases", asLedger).refused(403, "FORBIDDEN");
        control.post(ControlCluster.RECOVERY_OPERATOR, "/leases", asLedger).refused(403, "FORBIDDEN");
        control.post(null, "/leases", asLedger).refused(401, "UNAUTHENTICATED");
        RecoveryDriver driver = new RecoveryDriver(control);
        driver.lease("wallet", "short", 0, "FENCED", 1).refused(400, "INVALID_REQUEST");
        driver.lease("wallet", challenge, -1, "FENCED", 1).refused(400, "INVALID_REQUEST");
        driver.lease("wallet", challenge, 0, "CLOSED", 1).refused(400, "INVALID_REQUEST");
        assertThat(control.value("SELECT count(*) FROM service_watermark")).isEqualTo("0");
    }

    @Test
    void withoutTrustedStateThereIsNoLease() {
        // No trust document, so there is no control head to state.
        new RecoveryDriver(control)
                .lease("wallet", RecoveryDriver.challenge(), 0, "FENCED", 1)
                .refused(409, "TRUST_REQUIRED");
    }

    @Test
    void withoutAStateKeyThereIsNoLeaseAndNothingElseChanges() {
        control.close();
        control = new ControlHarness("db_it_lease_nokey", new ControlHarness.Options(false, false, List.of()));
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        driver.initiate();
        String before = control.value("SELECT concat(phase, ' ', epoch, ' ', log_seq) FROM control_head");

        driver.lease("wallet", RecoveryDriver.challenge(), 1, "FENCED", 1).refused(503, "RECOVERY_FENCE_UNAVAILABLE");

        assertThat(control.value("SELECT concat(phase, ' ', epoch, ' ', log_seq) FROM control_head"))
                .isEqualTo(before);
        assertThat(control.value("SELECT count(*) FROM lease_ack")).isEqualTo("0");
    }

    @Test
    void aGateReportCountsOnlyForTheAwaitedPhaseOfTheCurrentEpoch() {
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        driver.initiate();

        driver.leased("wallet", 0, "FENCED"); // an earlier epoch
        driver.leased("wallet", 1, "OPEN"); // not what is awaited
        driver.leased("wallet", 1, "REASSERTING");
        assertThat(control.value("SELECT count(*) FROM lease_ack")).isEqualTo("0");
        driver.leased("wallet", 1, "FENCED");
        driver.leased("wallet", 1, "FENCED");
        assertThat(control.rows("SELECT concat(service, ' ', gate_epoch, ' ', gate_phase) FROM lease_ack"))
                .containsExactly("wallet 1 FENCED");
    }

    @Test
    void intakeOpensOnlyAfterTheOwnersReportAnOpenGate() {
        control.registerTrust();
        RecoveryDriver driver = new RecoveryDriver(control);
        driver.toOpen();

        assertThat(driver.leased("transactions", 1, "OPEN").intake()).isFalse();
        assertThat(driver.leased("ledger", 1, "OPEN").intake()).isFalse();
        assertThat(driver.leased("wallet", 1, "OPEN").intake()).isFalse();
        assertThat(driver.leased("reconciliation", 1, "FENCED").intake()).isFalse();
        LeaseStatement last = driver.leased("reconciliation", 1, "OPEN");

        assertThat(last.intake()).isTrue();
        assertThat(last.phase()).isEqualTo("OPEN");
        assertThat(driver.leased("transactions", 1, "OPEN").intake()).isTrue();
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'INTAKE_OPENED'"))
                .isEqualTo("1");
    }
}
