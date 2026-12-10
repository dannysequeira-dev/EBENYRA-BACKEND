package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * The governed lift of a quarantine (ADR-021) against the real recovery control plane and the real services, in the
 * case that the lift exists for: the quarantined operation completes by its own recorded intent, a later incident
 * reconciles and a later complete recovery run passes, and the two authorities lift the quarantine.
 *
 * <p>What is real: the control plane (trust, incidents, tickets, evidence, approvals, the lift request, approvals,
 * authorization and the statement that it was applied), the four services over HTTP, their private databases, the
 * recovery runs of Reconciliation, the quarantine, the retry of the client that completes the operation, the
 * verification that Transactions makes of the lift with its own roots and state key, and the proof that its database
 * makes again. The two authorities are the sandbox bootstrap program with file keys that it generates.
 *
 * <p>What is a stand-in, and is not evidence of more than it is: Transactions is restored to a point before a deposit,
 * so that the Wallet and the Ledger hold an operation that Transactions forgot (the finding is real, as the first
 * test of that kind); the restore is not registered with the control plane, which the declaration of "nothing
 * restored" states; the authorities are not people and their keys are not in custody.
 */
class QuarantineLiftEndToEndIT {

    private static final String CONTROL = LaterIncident.CONTROL;

    private static RealControlPlane real;
    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;
    private static URI control;
    private static LaterIncident flow;

    @BeforeAll
    static void openTheSandbox() throws Exception {
        real = RealControlPlane.start();
        kernel = real.kernel;
        control = Kernel.url(real.control);
        reconciliation = kernel.startReconciliation();
        flow = new LaterIncident(real, () -> reconciliation);
        RealControlPlane.run("open", real.keys(), control.toString());
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
    }

    @AfterAll
    static void closeEverything() throws Exception {
        try {
            reconciliation.close();
        } finally {
            real.close();
        }
    }

    @Test
    void anOperationThatCompletedByItsRecordedIntentIsLiftedByTheTwoAuthoritiesInALaterIncident() throws Exception {
        // ===== Setup: Transactions forgets a deposit that the Wallet and the Ledger hold =====
        UUID wallet = kernel.fundedWallet("100.00");
        reconciliation.close();
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        String depositKey = key();
        UUID forgotten = succeeded(kernel.deposit(wallet, "25.00", depositKey)).id("operationId");
        String intent = Databases.value("ledger", "SELECT intent_hash FROM journal WHERE operation_id = ?", forgotten);
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();
        reconciliation = kernel.startReconciliation();
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
        Kernel.Balance balance = kernel.balance(wallet);
        String ledger = kernel.ledgerPosition(wallet);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM money_operation WHERE id = ?", forgotten))
                .isZero();

        // ===== Incident A: the finding, its quarantine, and the reopening =====
        UUID first = flow.reconciling("lift: the first incident finds an operation that Transactions forgot");
        Response run = flow.recoveryRun(first);
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        assertThat(run.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
        List<JsonNode> unknown = kernel.get(
                        Kernel.url(reconciliation),
                        OPERATIONS,
                        "/v1/reconciliation/discrepancies" + kernel.scopeQuery() + "&limit=500")
                .body()
                .get("discrepancies")
                .valueStream()
                .filter(node -> wallet.toString().equals(node.get("walletId").asString()))
                .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                .toList();
        assertThat(unknown).isNotEmpty();
        List<String> findings = unknown.stream()
                .map(node -> node.get("discrepancyId").asString())
                .toList();
        Response quarantined = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body(
                        "incidentId",
                        first,
                        "findings",
                        findings.stream()
                                .map(id -> Map.<String, Object>of(
                                        "findingId", id,
                                        "category", "OPERATION",
                                        "subject", forgotten,
                                        "expectedOperation", forgotten,
                                        "intentHash", intent))
                                .toList()));
        assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
        String finding = findings.getFirst();
        flow.advance(first, "AWAITING_AUTHORIZATION");

        // A lift in the first incident is refused: the incident is frozen for authorization, not reconciling.
        LaterIncident.refused(
                flow.operate("/incidents/" + first + "/lifts/" + finding, Map.of()), 409, "RECOVERY_PHASE_BLOCKED");
        flow.reopen(first);

        // ===== The client retries the same intent: the operation completes by its recorded intent =====
        Response retried =
                Kernel.await(() -> kernel.deposit(wallet, "25.00", depositKey), answer -> answer.status() != 503);
        assertThat(retried.status()).as(retried.body().toString()).isEqualTo(200);
        assertThat(retried.text("status")).as(retried.body().toString()).isEqualTo("SUCCEEDED");
        assertThat(retried.id("operationId")).isEqualTo(forgotten);
        assertThat(kernel.balance(wallet)).isEqualTo(balance);
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo(ledger);
        assertThat(kernel.journalsFor(forgotten)).isOne();
        assertThat(kernel.movementsFor(forgotten)).isOne();

        // ===== Incident B: reconciliation, a later complete run that passes =====
        UUID second = flow.reconciling("lift: the second incident reconciles after the operation completed");
        long epoch = Long.parseLong(flow.state("epoch"));
        // Before a run passed there is no basis for a lift.
        LaterIncident.refused(
                flow.operate("/incidents/" + second + "/lifts/" + finding, Map.of()), 409, "LIFT_BASIS_STALE");
        Response later = flow.recoveryRun(second);
        assertThat(later.status()).as(later.body().toString()).isEqualTo(200);
        assertThat(later.body().get("run").get("status").asString())
                .as(later.body().toString())
                .isEqualTo("PASSED");

        // ===== The lift: request, two approvals, authorization =====
        long operationsBefore = kernel.count("transactions", "SELECT count(*) FROM money_operation");
        long reservationsBefore = kernel.count("transactions", "SELECT count(*) FROM reservation");
        String walletStatus = Databases.value("wallet", "SELECT status FROM wallet_account WHERE id = ?", wallet);
        long holdsBefore = kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet);
        String quarantineBefore = Databases.value(
                "transactions",
                "SELECT concat_ws(' ', finding_id, incident_id, epoch, category, subject, expected_operation_id, intent_hash)"
                        + " FROM recovery_quarantine WHERE finding_id = ?",
                finding);

        // Callers without the permission may not ask for it, approve it or authorize it.
        assertThat(kernel.post(
                                control,
                                RealControlPlane.token("approval-submitter"),
                                CONTROL + "/incidents/" + second + "/lifts/" + finding,
                                Map.of(),
                                Map.of())
                        .status())
                .isEqualTo(403);
        Response request = flow.operate("/incidents/" + second + "/lifts/" + finding, Map.of());
        assertThat(request.status()).as(request.body().toString()).isEqualTo(200);
        assertThat(request.body().get("current").asBoolean()).isTrue();
        Files.writeString(flow.work("lift-request"), kernel.json.writeValueAsString(request.body()));
        // An authorization without both approvals is refused.
        LaterIncident.refused(
                flow.operate("/incidents/" + second + "/lifts/" + finding + "/authorize", Map.of()),
                403,
                "RECOVERY_AUTHORIZATION_INVALID");
        RealControlPlane.run("sign-lift", real.keys(), "technical");
        RealControlPlane.run("sign-lift", real.keys(), "financial");
        RealControlPlane.run("submit-lift-approvals", real.keys(), control.toString(), finding);
        Response authorized = flow.operate("/incidents/" + second + "/lifts/" + finding + "/authorize", Map.of());
        assertThat(authorized.status()).as(authorized.body().toString()).isEqualTo(200);
        // The incident cannot be frozen while the authorized lift is not stated as applied.
        LaterIncident.refused(
                flow.operate("/incidents/" + second + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION")),
                409,
                "LIFT_NOT_APPLIED");

        // ===== Transactions verifies it for itself and records it =====
        String path = "/v1/money/restore/incidents/" + second + "/quarantines/" + finding + "/lift";
        Map<String, Object> body = Map.of("tenantId", kernel.tenant, "bookId", kernel.book, "proof", authorized.body());
        // Nobody who holds no lift permission lifts anything, and a proof that is not whole is refused.
        assertThat(kernel.post(kernel.transactionsUri(), Kernel.RESTORE_ALL_OPERATOR, path, body)
                        .status())
                .isEqualTo(403);
        assertThat(kernel.post(kernel.transactionsUri(), Kernel.CASHIER, path, body)
                        .status())
                .isIn(401, 403);
        Map<String, Object> tampered = new java.util.HashMap<>(kernel.json.convertValue(
                authorized.body(), new tools.jackson.core.type.TypeReference<Map<String, Object>>() {}));
        List<Object> onlyOne = new ArrayList<>(List.of(((List<?>) tampered.get("approvals")).getFirst()));
        tampered.put("approvals", onlyOne);
        Response incomplete = kernel.post(
                kernel.transactionsUri(),
                Kernel.LIFT_OPERATOR,
                path,
                Map.of("tenantId", kernel.tenant, "bookId", kernel.book, "proof", tampered));
        assertThat(incomplete.status()).as(incomplete.body().toString()).isEqualTo(403);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM quarantine_lift"))
                .isZero();
        // Another scope than the quarantine's is refused, whoever asks.
        Response elsewhere = kernel.post(
                kernel.transactionsUri(),
                Kernel.LIFT_OPERATOR,
                path,
                Map.of("tenantId", kernel.otherTenant, "bookId", kernel.otherBook, "proof", authorized.body()));
        assertThat(elsewhere.status()).as(elsewhere.body().toString()).isGreaterThanOrEqualTo(400);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM quarantine_lift"))
                .isZero();

        // Two lifts at once record it once, and the same lift again changes nothing.
        CompletableFuture<Response> one = CompletableFuture.supplyAsync(
                () -> kernel.post(kernel.transactionsUri(), Kernel.LIFT_OPERATOR, path, body));
        CompletableFuture<Response> two = CompletableFuture.supplyAsync(
                () -> kernel.post(kernel.transactionsUri(), Kernel.LIFT_OPERATOR, path, body));
        Response firstLift = one.join();
        Response secondLift = two.join();
        assertThat(firstLift.status()).as(firstLift.body().toString()).isEqualTo(200);
        assertThat(secondLift.status()).as(secondLift.body().toString()).isEqualTo(200);
        assertThat(List.of(
                        firstLift.body().get("recorded").asBoolean(),
                        secondLift.body().get("recorded").asBoolean()))
                .containsExactlyInAnyOrder(true, false);
        assertThat(kernel.count("transactions", "SELECT count(*) FROM quarantine_lift WHERE finding_id = ?", finding))
                .isOne();
        Response again = kernel.post(kernel.transactionsUri(), Kernel.LIFT_OPERATOR, path, body);
        assertThat(again.status()).as(again.body().toString()).isEqualTo(200);
        assertThat(again.body().get("recorded").asBoolean()).isFalse();
        String other = "?tenantId=" + kernel.otherTenant + "&bookId=" + kernel.otherBook;
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_OPERATOR,
                                "/v1/money/restore/quarantines/" + finding + kernel.scopeQuery())
                        .text("status"))
                .isEqualTo("LIFTED");
        // Negative across tenant and book: a caller that covers both scopes is answered as for an unknown finding when
        // it
        // asks about the other one, and a caller that covers only the other scope is refused for the scope of the
        // quarantine.
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_OPERATOR,
                                "/v1/money/restore/quarantines/" + finding + other)
                        .status())
                .isEqualTo(404);
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_READER_OTHER,
                                "/v1/money/restore/quarantines/" + finding + kernel.scopeQuery())
                        .status())
                .isEqualTo(403);
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_READER_OTHER,
                                "/v1/money/restore/quarantines/" + finding + other)
                        .status())
                .isEqualTo(404);
        // The status read needs a scope: without one it is refused as a malformed request.
        assertThat(kernel.get(
                                kernel.transactionsUri(),
                                Kernel.LIFT_OPERATOR,
                                "/v1/money/restore/quarantines/" + finding)
                        .status())
                .isGreaterThanOrEqualTo(400);

        // ===== A lift moves nothing and decides nothing =====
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
        assertThat(Databases.value(
                        "transactions",
                        "SELECT concat_ws(' ', finding_id, incident_id, epoch, category, subject, expected_operation_id,"
                                + " intent_hash) FROM recovery_quarantine WHERE finding_id = ?",
                        finding))
                .isEqualTo(quarantineBefore);
        assertThat(Databases.value(
                        "transactions",
                        "SELECT concat_ws(' ', lift_incident_id, lift_epoch, disposition, scope)"
                                + " FROM quarantine_lift WHERE finding_id = ?",
                        finding))
                .isEqualTo(second + " " + epoch + " ORIGINAL_INTENT_RESOLVED " + kernel.tenant + "." + kernel.book);

        // ===== The control plane kept that it was applied, and the incident is frozen and reopened =====
        flow.advance(second, "AWAITING_AUTHORIZATION");
        flow.reopen(second);

        // The guard that the quarantine holds is the same after the lift: the key still refuses another payload.
        Response another = kernel.deposit(wallet, "26.00", depositKey);
        assertThat(another.status()).as(another.body().toString()).isGreaterThanOrEqualTo(400);
        assertThat(another.text("code")).as(another.body().toString()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(kernel.balance(wallet)).isEqualTo(balance);
        // And the same intent still returns the one operation.
        Response same = kernel.deposit(wallet, "25.00", depositKey);
        assertThat(same.status()).as(same.body().toString()).isEqualTo(200);
        assertThat(same.id("operationId")).isEqualTo(forgotten);
        assertThat(kernel.balance(wallet)).isEqualTo(balance);
    }
}
