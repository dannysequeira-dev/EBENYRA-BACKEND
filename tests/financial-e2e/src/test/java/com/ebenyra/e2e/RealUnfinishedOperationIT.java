package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.net.URI;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * ADR-024 slice H1-C, judged by the real recovery control plane and not by the stand-in: an operation that was unfinished
 * when the incident began is examined by Transactions during reassertion, and the control plane decides from what
 * Transactions and Reconciliation state whether the incident can be frozen for authorization.
 *
 * <p>Transactions, Reconciliation, the Wallet and the Ledger are the real services and state their own evidence with
 * their own credentials. The incident is taken as far as the freeze for authorization, which is where eligibility is
 * decided; no reopening is attempted. The restore is not registered or declared with the control plane (it declares
 * that nothing was restored, as {@link RealQuarantineEvidenceIT} does), so nothing here is evidence about a restore of
 * a database: the operations are unfinished because an owner response was lost, which leaves exactly the state that
 * a checkpoint of unfinished work leaves, with the owners holding what Transactions did not record.
 *
 * <p>Each test starts its own sandbox, because an incident that is not reopened leaves the services fenced.
 */
class RealUnfinishedOperationIT {

    private static final String CONTROL = "/v1/recovery-control";
    private static final String OPERATOR = RealControlPlane.token("recovery-operator");

    private RealControlPlane real;
    private Kernel kernel;
    private ConfigurableApplicationContext reconciliation;
    private URI control;

    private void openTheSandbox() throws Exception {
        real = RealControlPlane.start();
        kernel = real.kernel;
        control = Kernel.url(real.control);
        reconciliation = kernel.startReconciliation();
        RealControlPlane.run("open", real.keys(), control.toString());
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
    }

    @AfterEach
    void closeEverything() throws Exception {
        try {
            if (reconciliation != null) {
                reconciliation.close();
            }
        } finally {
            if (real != null) {
                real.close();
            }
        }
    }

    private static void eventually(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for " + what).isBefore(deadline);
            Thread.sleep(500);
        }
    }

    private Response operate(String path, Object body) {
        return kernel.post(control, OPERATOR, CONTROL + path, body, Map.of());
    }

    private String state(String field) {
        return kernel.get(control, OPERATOR, CONTROL + "/state").text(field);
    }

    private void advance(UUID incident, String phase) throws InterruptedException {
        eventually(
                "the incident moves to " + phase,
                180,
                () -> operate("/incidents/" + incident + "/phase", Map.of("phase", phase))
                                .status()
                        == 200);
    }

    private void awaitGates(String gate) throws InterruptedException {
        for (String service : RealControlPlane.FINANCIAL) {
            eventually(
                    "the gate of " + service + " is " + gate,
                    120,
                    () -> RealControlPlane.gate(service).equals(gate));
        }
    }

    private static String stateOf(UUID operation) {
        return Databases.value(
                "transactions", "SELECT status || '/' || step FROM money_operation WHERE id = ?", operation);
    }

    private record Incident(UUID id, long epoch) {}

    /**
     * A new incident, fenced, with the restore declared as nothing restored, and every service on a gate that is
     * ready for reassertion. The links to the owners keep failing until every service is fenced, so that no saga
     * finishes the unfinished operation first.
     */
    private Incident reassertionPhase() throws InterruptedException {
        UUID incident = UUID.randomUUID();
        assertThat(operate("/incidents", Map.of("incidentId", incident.toString(), "reason", "unfinished operations"))
                        .status())
                .isEqualTo(200);
        long epoch = Long.parseLong(state("epoch"));
        eventually(
                "the services acknowledge a fenced gate",
                180,
                () -> state("phase").equals("FENCED"));
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        assertThat(operate(
                                "/incidents/" + incident + "/restore-declaration",
                                Map.of("checkpointSequence", 0, "restoredServices", List.of()))
                        .status())
                .isEqualTo(200);
        advance(incident, "REASSERTING");
        awaitGates(epoch + "|REASSERTING");
        return new Incident(incident, epoch);
    }

    private Response reassert(Incident incident) {
        Response reasserted = Kernel.await(
                () -> kernel.post(
                        kernel.transactionsUri(),
                        Kernel.RESTORE_ALL_OPERATOR,
                        "/v1/money/restore/reassertions",
                        Map.of("incidentId", incident.id())),
                answer -> answer.status() != 503);
        assertThat(reasserted.status()).as(reasserted.body().toString()).isEqualTo(200);
        return reasserted;
    }

    private Response recoveryRun(UUID incident) {
        return Kernel.await(
                () -> kernel.post(
                        Kernel.url(reconciliation),
                        OPERATIONS,
                        "/v1/reconciliation/recovery-runs",
                        kernel.body("incidentId", incident, "checkpointSequence", 0)),
                answer -> answer.status() != 503);
    }

    private static Response stateAsOperator(Kernel kernel, URI control, UUID incident, long epoch, String escalation) {
        CanonicalStatement review = new CanonicalStatement(
                "ebenyra-recovery-escalation-review/1",
                List.of(
                        new CanonicalStatement.Field("incident", incident.toString()),
                        new CanonicalStatement.Field("epoch", Long.toString(epoch)),
                        new CanonicalStatement.Field("escalation-id", escalation),
                        new CanonicalStatement.Field("disposition", "ACCEPTED")));
        return kernel.post(
                control,
                OPERATOR,
                CONTROL + "/incidents/" + incident + "/evidence",
                Map.of("statement", Base64.getEncoder().encodeToString(review.bytes())),
                Map.of());
    }

    @Test
    void aRestoreWithAPendingDepositResolvesAndTheRealControlPlaneFreezesTheIncidentForAuthorization()
            throws Exception {
        openTheSandbox();
        UUID wallet = kernel.fundedWallet("100.00");
        // The Wallet applies the credit and the answer is lost: the deposit is pending at the credit, and the owners
        // hold what Transactions did not record.
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(stateOf(deposit)).isEqualTo("PENDING/WALLET_CREDIT");

        Incident incident = reassertionPhase();
        Response report = reassert(incident);

        // Transactions examined the operation from what the owners hold, finished it, and the control plane kept what
        // it stated: the passes, the operations and their escalations.
        assertThat(report.body().get("evidenceKept").asBoolean()).isTrue();
        assertThat(report.body().get("settled").asBoolean()).isTrue();
        assertThat(stateOf(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        advance(incident.id(), "RECONCILING");
        Thread.sleep(2_000);

        Response run = recoveryRun(incident.id());
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        assertThat(run.body().get("run").get("status").asString()).isEqualTo("PASSED");
        assertThat(run.body().get("evidenceKept").asBoolean())
                .as(run.body().toString())
                .isTrue();

        // The real control plane judges: the last pass examined every operation, the run read no pending operation, and
        // nothing is unfinished or escalated, so the incident can be frozen for the two authorities.
        Response awaiting =
                operate("/incidents/" + incident.id() + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION"));
        assertThat(awaiting.status()).as(awaiting.body().toString()).isEqualTo(200);
        JsonNode binding = kernel.get(control, OPERATOR, CONTROL + "/incidents/" + incident.id() + "/binding")
                .body();
        List<String> kinds = binding.get("items")
                .valueStream()
                .map(item -> new String(
                        Base64.getDecoder().decode(item.get("statement").asString())))
                .map(text -> text.substring(0, text.indexOf('\n')))
                .toList();
        assertThat(kinds)
                .contains(
                        "ebenyra-recovery-operation/1", "ebenyra-recovery-reassertion-pass/2", "ebenyra-recovery-run/3")
                .doesNotContain("ebenyra-recovery-reassertion-pass/1", "ebenyra-recovery-run/2");
        String document = binding.get("evidenceDocument").asString();
        assertThat(document).contains("\npass-inventories=").contains("\noperations=");
        // The operation that was finished is among the statements, as a confirmed operation that reached DONE.
        assertThat(binding.get("items")
                        .valueStream()
                        .map(item -> new String(
                                Base64.getDecoder().decode(item.get("statement").asString())))
                        .anyMatch(text -> text.startsWith("ebenyra-recovery-operation/1\n")
                                && text.contains("operation=" + deposit + "\n")
                                && text.contains("class=CONFIRMED\n")
                                && text.contains("step-before=WALLET_CREDIT\n")
                                && text.contains("step-after=DONE\n")))
                .isTrue();
    }

    @Test
    void anOperationThatCannotBeResolvedKeepsTheIncidentIneligibleEvenAfterAnOperatorReviewedItsEscalation()
            throws Exception {
        openTheSandbox();
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        // The Wallet binds the decision and the answer is lost: the finalization is pending at the binding, and its
        // journal was never posted.
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/binding");
        UUID win = pending(kernel.win(CASINO, reservation, "90.00", key())).id("operationId");
        assertThat(stateOf(win)).isEqualTo("PENDING/WALLET_BIND");

        Incident incident = reassertionPhase();
        Response report = reassert(incident);

        // The binding is a fact at the Wallet and is recorded; the journal is absent and is never sent. The operation
        // is
        // examined and escalated, and the pass is quiet: Transactions says that it is still unfinished.
        assertThat(report.body().get("evidenceKept").asBoolean()).isTrue();
        assertThat(report.body().get("settled").asBoolean()).isTrue();
        assertThat(report.body().get("unfinishedAfter").asLong()).isOne();
        assertThat(stateOf(win)).isEqualTo("PENDING/LEDGER_POST");
        advance(incident.id(), "RECONCILING");
        Thread.sleep(2_000);

        Response run = recoveryRun(incident.id());
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        assertThat(run.body().get("evidenceKept").asBoolean())
                .as(run.body().toString())
                .isTrue();
        // Reconciliation read the pending operation and says that it cannot conclude about its wallet.
        assertThat(run.body().get("run").get("status").asString()).isEqualTo("INCONCLUSIVE");

        String phase = "/incidents/" + incident.id() + "/phase";
        Response early = operate(phase, Map.of("phase", "AWAITING_AUTHORIZATION"));
        assertThat(early.status()).as(early.body().toString()).isEqualTo(409);
        assertThat(early.text("code")).isEqualTo("EVIDENCE_INCOMPLETE");

        // An operator looks at the escalation and accepts it. The review is kept, and it does not clear it.
        String escalation = Databases.value(
                "transactions",
                "SELECT id FROM recovery_escalation WHERE operation_id = ? AND reason LIKE 'UNFINISHED\\_%'",
                win);
        Response reviewed = stateAsOperator(kernel, control, incident.id(), incident.epoch(), escalation);
        assertThat(reviewed.status()).as(reviewed.body().toString()).isEqualTo(200);
        Response afterReview = operate(phase, Map.of("phase", "AWAITING_AUTHORIZATION"));
        assertThat(afterReview.status()).as(afterReview.body().toString()).isEqualTo(409);
        assertThat(afterReview.text("code")).isEqualTo("EVIDENCE_INCOMPLETE");
        assertThat(afterReview.text("message")).contains("a review never clears it");
        assertThat(state("phase")).isEqualTo("RECONCILING");
        // The control plane never reopens it: the incident is not frozen for authorization, so there is no evidence
        // for two authorities to sign, and a reopening is refused. Intake stays refused and the services stay fenced.
        Response reopened = operate("/incidents/" + incident.id() + "/reopen", Map.of());
        assertThat(reopened.status()).as(reopened.body().toString()).isGreaterThanOrEqualTo(400);
        assertThat(state("phase")).isEqualTo("RECONCILING");
        assertThat(state("intake")).isEqualTo("false");
        Response intake = kernel.deposit(wallet, "1.00", key());
        assertThat(intake.status()).as(intake.body().toString()).isEqualTo(503);
        // Nothing was sent to an owner to get here: the stake is still decided and no journal exists.
        assertThat(kernel.journalsFor(win)).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
    }
}
