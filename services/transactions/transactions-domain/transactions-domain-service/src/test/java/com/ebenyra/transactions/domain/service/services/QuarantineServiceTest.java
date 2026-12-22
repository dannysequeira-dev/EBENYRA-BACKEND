package com.ebenyra.transactions.domain.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.service.dto.command.QuarantineFinding;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineReport;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineService;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** A quarantine is applied only after the control plane kept it. */
class QuarantineServiceTest {

    private static final UUID INCIDENT = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private AdmittedContext admission = new AdmittedContext(4, INCIDENT.toString(), "RECONCILING");
    private final UnitOfWork inline = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            return work.apply(admission);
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
    private final QuarantineService service = new QuarantineServiceImpl(quarantines, evidence, gate, inline);

    private static QuarantineFinding entry(String id) {
        UUID operation = UUID.randomUUID();
        return new QuarantineFinding(id, QuarantineFinding.Category.OPERATION, operation, operation, "a".repeat(64));
    }

    @Test
    void staleEpochCannotPersistQuarantine() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        admission = new AdmittedContext(5, INCIDENT.toString(), "RECONCILING");

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH"));

        verify(quarantines, never()).add(any());
        verify(evidence).submit(any(), any());
    }

    @Test
    void aQuarantineForAnotherIncidentThanTheLeaseNamesIsRefusedBeforeAnythingIsSent() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(UUID.randomUUID().toString());

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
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

        QuarantineReport report = service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"), entry("f-2")));

        assertThat(report.quarantined()).isEqualTo(2);
        verify(quarantines, org.mockito.Mockito.times(2)).add(any());
        // Each quarantine and then that it was applied: four statements.
        verify(evidence, org.mockito.Mockito.times(4)).submit(any(), any());
    }

    @Test
    void theStatementsAreTheQuarantineOfTheScopeAndThenThatItWasApplied() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        when(quarantines.add(any())).thenReturn(true);

        service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1")));

        org.mockito.ArgumentCaptor<byte[]> statements = org.mockito.ArgumentCaptor.forClass(byte[].class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(evidence, quarantines);
        order.verify(evidence).submit(any(), statements.capture());
        order.verify(quarantines).add(any());
        order.verify(evidence).submit(any(), statements.capture());
        assertThat(new String(statements.getAllValues().get(0), java.nio.charset.StandardCharsets.UTF_8))
                .startsWith("ebenyra-recovery-quarantine/2\n")
                .contains("\nfinding-id=f-1\nscope=" + SCOPE.tenantId() + "." + SCOPE.bookId() + "\n");
        assertThat(new String(statements.getAllValues().get(1), java.nio.charset.StandardCharsets.UTF_8))
                .startsWith("ebenyra-recovery-quarantine-applied/1\n")
                .contains("\nfinding-id=f-1\nproposal=");
    }

    @Test
    void aQuarantineThatWasAppliedBeforeIsStatedAsAppliedAgainByCallingAgain() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        when(quarantines.add(any())).thenReturn(false);

        QuarantineReport report = service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1")));

        assertThat(report.quarantined()).isZero();
        verify(evidence, org.mockito.Mockito.times(2)).submit(any(), any());
    }

    @Test
    void aQuarantineThatCouldNotBeAppliedIsNeverStatedAsApplied() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        when(quarantines.add(any())).thenThrow(Problem.conflict("RECOVERY_PHASE_BLOCKED", "not reconciling"));

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
                .isInstanceOf(Problem.class);

        verify(evidence, org.mockito.Mockito.times(1)).submit(any(), any());
    }

    @Test
    void aControlPlaneThatDoesNotKeepTheAppliedStatementIsReportedAndRetryable() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any()))
                .thenReturn(
                        new RecoveryControlEvidence.Receipt(true, "KEPT"),
                        new RecoveryControlEvidence.Receipt(false, "UNAVAILABLE_503"));
        when(quarantines.add(any())).thenReturn(true);

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_KEPT");
                    assertThat(problem.retryable()).isTrue();
                });
    }

    @Test
    void anErrorOfTheControlPlaneItselfIsRetryableAndNotAConflict() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "UNAVAILABLE_503"));

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.retryable()).isTrue();
                    assertThat(problem.kind()).isEqualTo(com.ebenyra.common.domain.exceptions.ErrorKind.UNAVAILABLE);
                });
        verify(quarantines, never()).add(any());
    }

    @Test
    void aQuarantineTheControlPlaneRefusedIsNeverApplied() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "REFUSED_409"));

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_KEPT"));

        verify(quarantines, never()).add(any());
    }

    @Test
    void anUnreachableControlPlaneAppliesNothingAndIsRetryable() {
        when(gate.currentEpoch()).thenReturn(4L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "UNREACHABLE"));

        assertThatThrownBy(() -> service.quarantine(INCIDENT, SCOPE, List.of(entry("f-1"))))
                .isInstanceOfSatisfying(
                        Problem.class,
                        problem -> assertThat(problem.retryable()).isTrue());

        verify(quarantines, never()).add(any());
    }
}
