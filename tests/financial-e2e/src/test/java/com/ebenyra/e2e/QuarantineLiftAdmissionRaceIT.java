package com.ebenyra.e2e;

import static com.ebenyra.e2e.LiftSandbox.epochB;
import static com.ebenyra.e2e.LiftSandbox.finding;
import static com.ebenyra.e2e.LiftSandbox.flow;
import static com.ebenyra.e2e.LiftSandbox.kernel;
import static com.ebenyra.e2e.LiftSandbox.lifts;
import static com.ebenyra.e2e.LiftSandbox.monitor;
import static com.ebenyra.e2e.LiftSandbox.proofB;
import static com.ebenyra.e2e.LiftSandbox.refusal;
import static com.ebenyra.e2e.LiftSandbox.scope;
import static com.ebenyra.e2e.LiftSandbox.second;
import static com.ebenyra.e2e.LiftSandbox.service;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.e2e.LiftSandbox.HookedGate;
import com.ebenyra.e2e.LiftSandbox.ObservedEvidence;
import com.ebenyra.infrastructure.recoveryadmission.FenceCoordinator;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * T10.2 regression (the former reproduction): the lift is verified against the incident and epoch that the lift service
 * reads before its transaction, and the recovery context changes before the write is admitted. The lift must be
 * refused and nothing may be written. Before the correction it was recorded under an epoch and incident that the write
 * was not admitted under.
 *
 * <p>Real: control plane, the two authorities, the four services, PostgreSQL, the lift service and its repositories, the
 * real {@code UnitOfWork}, {@code AdmissionGate} and {@code FenceMonitor}. Injected: a delegating {@link AdmissionGate} that
 * runs a hook exactly once after the advisory read of the epoch, to place a recovery transition deterministically in the
 * window, and an observing evidence port. The tests run in order and share the sandbox; the positive cases are in
 * {@code QuarantineLiftAdmissionIT}, which needs the authorization that this class ends by replacing the epoch.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class QuarantineLiftAdmissionRaceIT {

    @BeforeAll
    static void openTheSandbox() throws Exception {
        LiftSandbox.open();
    }

    @AfterAll
    static void closeEverything() throws Exception {
        LiftSandbox.close();
    }

    @Test
    @Order(1)
    void aLeaseLostBetweenTheAdvisoryReadsAndTheAdmissionRefusesTheLiftAndRecordsNothing() {
        ObservedEvidence evidence = new ObservedEvidence(kernel.transactions.getBean(RecoveryControlEvidence.class));
        HookedGate lost = new HookedGate(kernel.transactions.getBean(AdmissionGate.class));
        lost.armAfterEpochRead(monitor::fence);

        // The coordinator ticks on its own monitor. Held here, so that no tick restores the lease between the loss and
        // the admission.
        FenceCoordinator coordinator = kernel.transactions.getBean(FenceCoordinator.class);
        Problem refused;
        synchronized (coordinator) {
            refused = refusal(() -> service(lost, evidence).lift(second, finding, scope, proofB));
        }

        assertThat(refused.code()).isEqualTo("RECOVERY_FENCE_UNAVAILABLE");
        assertThat(refused.retryable()).isTrue();
        assertThat(lost.admissions.get()).isOne();
        assertThat(lost.admitted.get()).isNull();
        assertThat(lifts()).isZero();
        assertThat(evidence.insideTransaction).isEmpty();
    }

    @Test
    @Order(2)
    void aLaterIncidentThatReplacesTheEpochBeforeTheAdmissionRefusesTheLiftAndRecordsNothing() throws Exception {
        // The lease comes back on its own; the later incident then replaces it between the read and the admission.
        Kernel.await(() -> monitor.lease().isPresent(), present -> present);
        ObservedEvidence evidence = new ObservedEvidence(kernel.transactions.getBean(RecoveryControlEvidence.class));
        HookedGate raced = new HookedGate(kernel.transactions.getBean(AdmissionGate.class));
        AtomicReference<UUID> later = new AtomicReference<>();
        raced.armAfterEpochRead(() -> {
            try {
                UUID incident =
                        flow.reconciling("regression: a later incident replaces the one that the lift was verified in");
                later.set(incident);
                // Deterministic: do not let the lift reach its admission before the service holds the lease of the
                // later epoch in RECONCILING and its gate row carries the same epoch (the row stays fenced while the
                // lease is reconciling, which is what admits a quarantine or a lift), so that an admitted context
                // exists and the refusal comes from the comparison inside the transaction.
                long epoch = Long.parseLong(flow.state("epoch"));
                Kernel.await(
                        () -> monitor.lease()
                                .filter(lease -> lease.epoch() == epoch
                                        && lease.statement().phase().equals("RECONCILING")
                                        && incident.toString()
                                                .equals(lease.statement().incident()))
                                .isPresent(),
                        held -> held);
                Kernel.await(() -> RealControlPlane.gate("transactions"), gate -> gate.startsWith(epoch + "|"));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        Problem refused = refusal(() -> service(raced, evidence).lift(second, finding, scope, proofB));

        UUID third = later.get();
        assertThat(third).isNotNull().isNotEqualTo(second);
        assertThat(Long.parseLong(flow.state("epoch"))).isGreaterThan(epochB);
        // The write was admitted under the later incident and epoch, which differ from the signed request: the refusal
        // is the comparison inside the transaction, never an earlier refusal and never a record under epoch B.
        assertThat(raced.admitted.get()).as("an admitted context exists").isNotNull();
        assertThat(raced.admitted.get().epoch()).isNotEqualTo(epochB);
        assertThat(raced.admitted.get().incident())
                .isNotEqualTo(second.toString())
                .isEqualTo(third.toString());
        assertThat(raced.refusal.get()).isNull();
        assertThat(refused.code()).isIn("INCIDENT_MISMATCH", "LIFT_MISMATCH");
        assertThat(lifts()).isZero();
        assertThat(evidence.insideTransaction).isEmpty();
    }

    @Test
    @Order(3)
    void theLiftOfTheReplacedEpochIsStillRefusedLaterAndNothingIsRecorded() {
        ObservedEvidence evidence = new ObservedEvidence(kernel.transactions.getBean(RecoveryControlEvidence.class));
        HookedGate gate = new HookedGate(kernel.transactions.getBean(AdmissionGate.class));

        Problem refused = refusal(() -> service(gate, evidence).lift(second, finding, scope, proofB));

        // Not racing any more: the advisory pre-read refuses it in the ordinary way, before any admission.
        assertThat(refused.code()).isIn("INCIDENT_MISMATCH", "LIFT_MISMATCH");
        assertThat(gate.admissions.get()).isZero();
        assertThat(lifts()).isZero();
    }
}
