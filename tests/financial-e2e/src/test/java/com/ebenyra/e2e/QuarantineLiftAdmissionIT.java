package com.ebenyra.e2e;

import static com.ebenyra.e2e.LiftSandbox.balance;
import static com.ebenyra.e2e.LiftSandbox.epochB;
import static com.ebenyra.e2e.LiftSandbox.finding;
import static com.ebenyra.e2e.LiftSandbox.holdsBefore;
import static com.ebenyra.e2e.LiftSandbox.kernel;
import static com.ebenyra.e2e.LiftSandbox.ledger;
import static com.ebenyra.e2e.LiftSandbox.lifts;
import static com.ebenyra.e2e.LiftSandbox.operationsBefore;
import static com.ebenyra.e2e.LiftSandbox.proofB;
import static com.ebenyra.e2e.LiftSandbox.reservationsBefore;
import static com.ebenyra.e2e.LiftSandbox.scope;
import static com.ebenyra.e2e.LiftSandbox.second;
import static com.ebenyra.e2e.LiftSandbox.service;
import static com.ebenyra.e2e.LiftSandbox.wallet;
import static com.ebenyra.e2e.LiftSandbox.walletStatus;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.e2e.LiftSandbox.HookedGate;
import com.ebenyra.e2e.LiftSandbox.ObservedEvidence;
import com.ebenyra.transactions.domain.service.dto.response.LiftReport;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.service.services.QuarantineLiftServiceImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * T10.2, the positive side: a lift under the correct context is recorded once however it is requested, the incident and
 * epoch that are stored are those that the write was admitted under and the two authorities signed, the statement to
 * the control plane never leaves inside a transaction, an interrupted statement is repeated by the same call, and a lift
 * moves nothing. Same sandbox and observation as {@code QuarantineLiftAdmissionRaceIT}.
 */
class QuarantineLiftAdmissionIT {

    @BeforeAll
    static void openTheSandbox() throws Exception {
        LiftSandbox.open();
    }

    @AfterAll
    static void closeEverything() throws Exception {
        LiftSandbox.close();
    }

    @Test
    void aLiftUnderTheCorrectContextIsRecordedOnceEvenWhenRequestedConcurrentlyAndAnInterruptedStatementIsRepeated() {
        ObservedEvidence evidence = new ObservedEvidence(kernel.transactions.getBean(RecoveryControlEvidence.class));
        // The first statement to the control plane is interrupted, whichever request makes it.
        evidence.interruptions.set(1);
        HookedGate gate = new HookedGate(kernel.transactions.getBean(AdmissionGate.class));
        QuarantineLiftServiceImpl lifting = service(gate, evidence);

        // Two requests at once: one record.
        CyclicBarrier together = new CyclicBarrier(2);
        List<CompletableFuture<Object>> attempts = new ArrayList<>();
        for (int n = 0; n < 2; n++) {
            attempts.add(CompletableFuture.<Object>supplyAsync(() -> {
                try {
                    together.await();
                    return lifting.lift(second, finding, scope, proofB);
                } catch (Problem problem) {
                    return problem;
                } catch (Exception e) {
                    return e;
                }
            }));
        }
        List<Object> answers = attempts.stream().map(CompletableFuture::join).toList();

        assertThat(lifts()).isOne();
        assertThat(answers).noneMatch(answer -> answer instanceof Exception && !(answer instanceof Problem));
        long recordedNow = answers.stream()
                .filter(LiftReport.class::isInstance)
                .map(LiftReport.class::cast)
                .filter(LiftReport::recorded)
                .count();
        assertThat(recordedNow).isLessThanOrEqualTo(1);
        answers.stream()
                .filter(Problem.class::isInstance)
                .map(Problem.class::cast)
                .forEach(problem -> {
                    assertThat(problem.code()).isEqualTo("LIFT_NOT_STATED");
                    assertThat(problem.retryable()).isTrue();
                });

        // The interrupted statement: the record is there, the same call again records nothing and states it.
        int admissionsBeforeReplays = gate.admissions.get();
        LiftReport retried = lifting.lift(second, finding, scope, proofB);
        assertThat(retried.recorded()).isFalse();
        assertThat(retried.applicationStated()).isTrue();
        LiftReport repeated = lifting.lift(second, finding, scope, proofB);
        assertThat(repeated.recorded()).isFalse();
        assertThat(lifts()).isOne();
        // A replay writes nothing and takes no admission.
        assertThat(gate.admissions.get()).isEqualTo(admissionsBeforeReplays);

        // What was stored is exactly what was admitted and signed, and the statement never left inside a transaction.
        AdmittedContext admitted = gate.admitted.get();
        assertThat(admitted).isNotNull();
        assertThat(admitted.epoch()).isEqualTo(epochB);
        assertThat(admitted.incident()).isEqualTo(second.toString());
        assertThat(Databases.value(
                        "transactions",
                        "SELECT concat_ws(' ', lift_incident_id, lift_epoch) FROM quarantine_lift WHERE finding_id = ?",
                        finding))
                .isEqualTo(second + " " + epochB);
        assertThat(evidence.insideTransaction).isNotEmpty().doesNotContain(true);

        // A lift moves nothing and decides nothing.
        assertThat(kernel.balance(wallet)).isEqualTo(balance);
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo(ledger);
        assertThat(Databases.value("wallet", "SELECT status FROM wallet_account WHERE id = ?", wallet))
                .isEqualTo(walletStatus);
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet))
                .isEqualTo(holdsBefore);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation"))
                .isEqualTo(operationsBefore);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM reservation"))
                .isEqualTo(reservationsBefore);
    }
}
