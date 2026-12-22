package com.ebenyra.infrastructure.recoveryadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.common.recoverytrust.OpeningFixture;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The order of admission: the gate is read first, which starts the server transaction and its
 * timeout, and only then is the lease relied on. The database is replaced by a stub that controls the
 * clock, so that the time between the read and the check is exact.
 */
class JdbcAdmissionGateTest {

    private static final long SECOND = 1_000_000_000L;

    private final OpeningFixture fixture = new OpeningFixture();
    private final AtomicLong clock = new AtomicLong(1_000 * SECOND);
    private final AtomicLong counter = new AtomicLong();
    private final List<String> admissions = new ArrayList<>();
    private int reads;
    private long advanceDuringRead;
    private JdbcAdmissionGate.Gate gate = new JdbcAdmissionGate.Gate(1, "FENCED", null);

    @BeforeEach
    void inTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @AfterEach
    void outOfTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private FenceMonitor monitor(boolean leased) {
        FenceProperties properties = new FenceProperties(
                OpeningFixture.ENVIRONMENT,
                OpeningFixture.DEPLOYMENT,
                "wallet",
                URI.create("http://control.invalid"),
                "token",
                fixture.state.publicKey(),
                0,
                Set.of(fixture.technicalRoot.fingerprint()),
                Set.of(fixture.financialRoot.fingerprint()),
                1,
                false,
                Duration.ofSeconds(10),
                null,
                null);
        LeaseSource source = (challenge, reported) -> {
            LeaseStatement statement = fixture.plain(challenge, 1, "FENCED");
            return new LeaseSource.Answer(
                    Base64.getEncoder().encodeToString(statement.bytes()), fixture.state.sign(statement.bytes()), null);
        };
        FenceMonitor monitor = new FenceMonitor(
                properties,
                source,
                () -> new com.ebenyra.infrastructure.recoveryadmission.GateView.State(1, "FENCED", 0),
                clock::get,
                () -> String.format("%032x", counter.incrementAndGet()));
        if (leased) {
            assertThat(monitor.refresh()).isTrue();
        }
        return monitor;
    }

    private JdbcAdmissionGate gateOf(FenceMonitor monitor) {
        return new JdbcAdmissionGate(
                new JdbcAdmissionGate.Database() {
                    @Override
                    public JdbcAdmissionGate.Gate readGateForShare() {
                        reads++;
                        clock.addAndGet(advanceDuringRead);
                        return gate;
                    }

                    @Override
                    public void setAdmission(String value) {
                        admissions.add(value);
                    }
                },
                monitor);
    }

    private static void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void aLeaseThatRunsOutBetweenTheGateReadAndTheCheckAdmitsNothing() {
        FenceMonitor monitor = monitor(true);
        JdbcAdmissionGate admission = gateOf(monitor);
        // The lease was valid when the transaction began. The read waits for the gate until it is not.
        advanceDuringRead = 11 * SECOND;

        assertCode(() -> admission.admit(AdmissionMode.RECORD), "RECOVERY_FENCE_UNAVAILABLE");

        assertThat(reads).isEqualTo(1);
        assertThat(admissions).isEmpty();
    }

    @Test
    void theGateIsReadBeforeTheLeaseIsAskedAnything() {
        // Without any lease the answer is a refusal, but the read has been made first: it is what
        // starts the transaction on the server and with it the transaction timeout.
        JdbcAdmissionGate admission = gateOf(monitor(false));

        assertCode(() -> admission.admit(AdmissionMode.RECORD), "RECOVERY_FENCE_UNAVAILABLE");

        assertThat(reads).isEqualTo(1);
        assertThat(admissions).isEmpty();
    }

    @Test
    void aLeaseThatStaysValidAdmitsAndStatesEpochModeAndLeasePhase() {
        FenceMonitor monitor = monitor(true);
        JdbcAdmissionGate admission = gateOf(monitor);
        advanceDuringRead = 2 * SECOND;

        admission.admit(AdmissionMode.RECORD);

        assertThat(admissions).containsExactly("1:RECORD:FENCED");
    }

    @Test
    void theAdmittedContextIsTheEpochIncidentAndPhaseOfTheLeaseThatTheCheckUsed() {
        FenceMonitor monitor = monitor(true);
        LeaseStatement used = monitor.lease().orElseThrow().statement();

        AdmittedContext context = gateOf(monitor).admit(AdmissionMode.RECORD);

        assertThat(context).isEqualTo(new AdmittedContext(used.epoch(), used.incident(), used.phase()));
        assertThat(context.epoch()).isEqualTo(1);
        assertThat(context.phase()).isEqualTo("FENCED");
        // The same epoch and phase that the database was told: one lease, one source.
        assertThat(admissions).containsExactly(context.epoch() + ":RECORD:" + context.phase());
    }

    @Test
    void aRefusedAdmissionReturnsNoContext() {
        FenceMonitor monitor = monitor(true);
        gate = new JdbcAdmissionGate.Gate(0, "FENCED", null);
        JdbcAdmissionGate admission = gateOf(monitor);
        AtomicReference<AdmittedContext> returned = new AtomicReference<>();

        assertCode(() -> returned.set(admission.admit(AdmissionMode.RECORD)), "RECOVERY_EPOCH_MISMATCH");

        assertThat(returned.get()).isNull();
        assertThat(admissions).isEmpty();
    }

    @Test
    void aGateOfAnotherEpochThanTheLeaseRefuses() {
        FenceMonitor monitor = monitor(true);
        gate = new JdbcAdmissionGate.Gate(0, "FENCED", null);

        assertCode(() -> gateOf(monitor).admit(AdmissionMode.RECORD), "RECOVERY_EPOCH_MISMATCH");
        assertThat(admissions).isEmpty();
    }

    @Test
    void resolvingIsRefusedWhileTheLeaseIsNotInTheReassertionPhase() {
        FenceMonitor monitor = monitor(true);
        gate = new JdbcAdmissionGate.Gate(1, "REASSERTING", null);

        assertCode(() -> gateOf(monitor).admit(AdmissionMode.RESOLVE), "RECOVERY_IN_PROGRESS");
        assertThat(admissions).isEmpty();
    }

    @Test
    void admissionOutsideATransactionIsAProgrammingError() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        JdbcAdmissionGate admission = gateOf(monitor(true));

        assertThatThrownBy(() -> admission.admit(AdmissionMode.RECORD)).isInstanceOf(IllegalStateException.class);
        assertThat(reads).isZero();
    }
}
