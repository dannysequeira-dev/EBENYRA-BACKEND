package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.e2e.Kernel.Response;
import java.net.URI;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * A recovery run with findings, the quarantine of one finding and the eligibility of the incident, all judged by the
 * real recovery control plane and not by the stand-in. Reconciliation and Transactions are the real services, and
 * they hand their own statements to the control plane with their own credentials. Every key is generated when the
 * test runs. Only the authorities are not involved: the incident is taken as far as the freeze for authorization,
 * which is where eligibility is decided, and no reopening is attempted.
 *
 * <p>Transactions is restored to a point before a deposit, so that the Wallet and the Ledger hold an operation that
 * Transactions forgot. The restore is not registered or declared with the control plane: it declares that nothing was
 * restored, which the control plane does not check, and the test is not evidence of anything about restores.
 */
class RealQuarantineEvidenceIT {

    private static final String CONTROL = "/v1/recovery-control";
    private static final String OPERATOR = RealControlPlane.token("recovery-operator");

    private static RealControlPlane real;
    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;
    private static URI control;

    @BeforeAll
    static void openTheSandbox() throws Exception {
        real = RealControlPlane.start();
        kernel = real.kernel;
        control = Kernel.url(real.control);
        reconciliation = kernel.startReconciliation();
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

    private static void eventually(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for " + what).isBefore(deadline);
            Thread.sleep(500);
        }
    }

    private static Response operate(String path, Object body) {
        return kernel.post(control, OPERATOR, CONTROL + path, body, Map.of());
    }

    private static String state(String field) {
        return kernel.get(control, OPERATOR, CONTROL + "/state").text(field);
    }

    private static void advance(UUID incident, String phase) throws InterruptedException {
        eventually(
                "the incident moves to " + phase,
                180,
                () -> operate("/incidents/" + incident + "/phase", Map.of("phase", phase))
                                .status()
                        == 200);
    }

    private static void awaitGates(String gate) throws InterruptedException {
        for (String service : RealControlPlane.FINANCIAL) {
            eventually(
                    "the gate of " + service + " is " + gate,
                    120,
                    () -> RealControlPlane.gate(service).equals(gate));
        }
    }

    /** What Transactions would state for a quarantine, with its credential at the control plane. */
    private static Response stateAsTransactions(
            UUID incident, long epoch, String finding, UUID subject, UUID operation, String intent, String scope) {
        CanonicalStatement quarantine = new CanonicalStatement(
                "ebenyra-recovery-quarantine/2",
                List.of(
                        new CanonicalStatement.Field("incident", incident.toString()),
                        new CanonicalStatement.Field("epoch", Long.toString(epoch)),
                        new CanonicalStatement.Field("category", "OPERATION"),
                        new CanonicalStatement.Field("subject", subject.toString()),
                        new CanonicalStatement.Field("expected-operation", operation.toString()),
                        new CanonicalStatement.Field("intent-hash", intent),
                        new CanonicalStatement.Field("finding-id", finding),
                        new CanonicalStatement.Field("scope", scope)));
        return kernel.post(
                control,
                RealControlPlane.token("recovery-transactions"),
                CONTROL + "/incidents/" + incident + "/evidence",
                Map.of("statement", Base64.getEncoder().encodeToString(quarantine.bytes())),
                Map.of());
    }

    @Test
    void aRecoveryRunItsQuarantineAndTheEligibilityAreJudgedByTheRealControlPlane() throws Exception {
        UUID wallet = kernel.fundedWallet("100.00");
        reconciliation.close();
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        UUID forgotten = succeeded(kernel.deposit(wallet, "25.00", key())).id("operationId");
        String intent = Databases.value("ledger", "SELECT intent_hash FROM journal WHERE operation_id = ?", forgotten);
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();
        reconciliation = kernel.startReconciliation();
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }

        // A new incident, as far as the run of Reconciliation.
        UUID incident = UUID.randomUUID();
        assertThat(operate("/incidents", Map.of("incidentId", incident.toString(), "reason", "quarantine evidence"))
                        .status())
                .isEqualTo(200);
        long epoch = Long.parseLong(state("epoch"));
        eventually(
                "the services acknowledge a fenced gate",
                180,
                () -> state("phase").equals("FENCED"));
        assertThat(operate(
                                "/incidents/" + incident + "/restore-declaration",
                                Map.of("checkpointSequence", 0, "restoredServices", List.of()))
                        .status())
                .isEqualTo(200);
        advance(incident, "REASSERTING");
        awaitGates(epoch + "|REASSERTING");
        // The gates say REASSERTING; the services take the command once their verified lease says so too.
        Response reasserted = Kernel.await(
                () -> kernel.post(
                        kernel.transactionsUri(),
                        Kernel.RESTORE_ALL_OPERATOR,
                        "/v1/money/restore/reassertions",
                        Map.of("incidentId", incident)),
                answer -> answer.status() != 503);
        assertThat(reasserted.status()).as(reasserted.body().toString()).isEqualTo(200);
        assertThat(reasserted.body().get("evidenceKept").asBoolean()).isTrue();
        advance(incident, "RECONCILING");
        // The gates keep their reassertion state; the services hold a lease of the new phase within a moment.
        Thread.sleep(2_000);

        Response run = Kernel.await(
                () -> kernel.post(
                        Kernel.url(reconciliation),
                        OPERATIONS,
                        "/v1/reconciliation/recovery-runs",
                        kernel.body("incidentId", incident, "checkpointSequence", 0)),
                answer -> answer.status() != 503);
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        assertThat(run.body().get("run").get("status").asString()).isEqualTo("DISCREPANCIES");
        assertThat(run.body().get("evidenceKept").asBoolean())
                .as(run.body().toString())
                .isTrue();
        // The Wallet and the Ledger may each state the forgotten operation: every such finding has to be quarantined.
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
        unknown.forEach(node -> assertThat(node.get("quarantineProposal").asString())
                .isEqualTo("OPERATION:" + forgotten + ":" + forgotten + ":" + intent));
        String findingId = unknown.getFirst().get("discrepancyId").asString();
        String scope = kernel.scopeQuery().replace("?tenantId=", "").replace("&bookId=", ".");

        // Nothing is quarantined yet: the run has a finding that no quarantine resolves.
        Response early = operate("/incidents/" + incident + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION"));
        assertThat(early.status()).as(early.body().toString()).isEqualTo(409);
        assertThat(early.text("code")).isEqualTo("EVIDENCE_INCOMPLETE");

        // A quarantine that is not the proposal of the run is refused by the control plane, in the form that the
        // run's own statement states it, and nothing is applied by Transactions for it.
        Response mismatched =
                stateAsTransactions(incident, epoch, findingId, forgotten, forgotten, "b".repeat(64), scope);
        assertThat(mismatched.status()).as(mismatched.body().toString()).isEqualTo(409);
        assertThat(mismatched.text("code")).isEqualTo("QUARANTINE_MISMATCH");
        Response elsewhere =
                stateAsTransactions(incident, epoch, findingId, forgotten, forgotten, intent, "other.scope");
        assertThat(elsewhere.text("code")).isEqualTo("QUARANTINE_MISMATCH");
        List<Map<String, Object>> findings = List.of(Map.<String, Object>of(
                "findingId", findingId,
                "category", "OPERATION",
                "subject", forgotten,
                "expectedOperation", forgotten,
                "intentHash", "b".repeat(64)));
        Response refused = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body("incidentId", incident, "findings", findings));
        assertThat(refused.status()).as(refused.body().toString()).isEqualTo(409);
        assertThat(refused.text("code")).isEqualTo("QUARANTINE_NOT_KEPT");
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", findingId))
                .isZero();

        // The proposal itself is kept, applied and stated as applied, and the incident can be frozen.
        Response quarantined = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body(
                        "incidentId",
                        incident,
                        "findings",
                        unknown.stream()
                                .map(node -> Map.<String, Object>of(
                                        "findingId", node.get("discrepancyId").asString(),
                                        "category", "OPERATION",
                                        "subject", forgotten,
                                        "expectedOperation", forgotten,
                                        "intentHash", intent))
                                .toList()));
        assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
        assertThat(quarantined.body().get("evidenceKept").asBoolean()).isTrue();
        assertThat(kernel.count(
                        "transactions", "SELECT count(*) FROM recovery_quarantine WHERE finding_id = ?", findingId))
                .isOne();
        Response awaiting = operate("/incidents/" + incident + "/phase", Map.of("phase", "AWAITING_AUTHORIZATION"));
        assertThat(awaiting.status()).as(awaiting.body().toString()).isEqualTo(200);
        JsonNode items = kernel.get(control, OPERATOR, CONTROL + "/incidents/" + incident + "/binding")
                .body()
                .get("items");
        assertThat(items.valueStream()
                        .map(item -> new String(
                                Base64.getDecoder().decode(item.get("statement").asString())))
                        .filter(text -> text.startsWith("ebenyra-recovery-quarantine"))
                        .map(text -> text.substring(0, text.indexOf('\n')))
                        .toList())
                .containsExactlyInAnyOrderElementsOf(unknown.stream()
                        .flatMap(node -> java.util.stream.Stream.of(
                                "ebenyra-recovery-quarantine/2", "ebenyra-recovery-quarantine-applied/1"))
                        .toList());
    }
}
