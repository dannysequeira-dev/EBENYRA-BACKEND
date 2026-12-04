package com.ebenyra.transactions.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.transactions.application.port.Quarantines;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.Quarantine;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** A quarantine is applied only after the control plane kept it. */
class QuarantineServiceTest {

    private static final UUID INCIDENT = UUID.randomUUID();
    private static final UnitOfWork INLINE = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    };

    private final Quarantines quarantines = mock(Quarantines.class);
    private final RecoveryControlEvidence evidence = mock(RecoveryControlEvidence.class);
    private final AdmissionGate gate = mock(AdmissionGate.class);
    private final QuarantineService service = new QuarantineService(quarantines, evidence, gate, INLINE);

    private static QuarantineService.Entry entry(String id) {
        UUID operation = UUID.randomUUID();
        return new QuarantineService.Entry(id, Quarantine.Category.OPERATION, operation, operation, "a".repeat(64));
    }

    @Test
    void aQuarantineForAnotherIncidentThanTheLeaseNamesIsRefusedBeforeAnythingIsSent() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(UUID.randomUUID().toString());

        assertThatThrownBy(() -> service.quarantine(INCIDENT, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INCIDENT_MISMATCH"));

        verify(evidence, never()).submit(any(), any());
        verify(quarantines, never()).add(any());
    }

    @Test
    void aQuarantineTheControlPlaneKeptIsApplied() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        when(quarantines.add(any())).thenReturn(true);

        QuarantineService.Report report = service.quarantine(INCIDENT, List.of(entry("f-1"), entry("f-2")));

        assertThat(report.quarantined()).isEqualTo(2);
        verify(quarantines, org.mockito.Mockito.times(2)).add(any());
    }

    @Test
    void aQuarantineTheControlPlaneRefusedIsNeverApplied() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "REFUSED_409"));

        assertThatThrownBy(() -> service.quarantine(INCIDENT, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_KEPT"));

        verify(quarantines, never()).add(any());
    }

    @Test
    void anUnreachableControlPlaneAppliesNothingAndIsRetryable() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "UNREACHABLE"));

        assertThatThrownBy(() -> service.quarantine(INCIDENT, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(
                        Problem.class,
                        problem -> assertThat(problem.retryable()).isTrue());

        verify(quarantines, never()).add(any());
    }
}
