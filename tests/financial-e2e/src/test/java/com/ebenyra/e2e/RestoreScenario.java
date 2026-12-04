package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Drives the four services through a declared restore against the stand-in control plane: an incident,
 * the restore of some databases, the reassertion phase, reconciliation and the reopening. Every
 * service verifies what the stand-in sends with the code it runs in production.
 */
final class RestoreScenario {

    static final List<String> SERVICES = List.of("wallet", "ledger", "transactions");

    private final Kernel kernel;
    private final TestControlPlane control = TestControlPlane.shared();
    /** The incident that the leases name; a command of a recovery that names another one is refused. */
    UUID incident = control.incidentId();

    RestoreScenario(Kernel kernel) {
        this.kernel = kernel;
    }

    private static String gate(String service) {
        return Databases.value(service, "SELECT concat(epoch, '|', phase) FROM recovery_gate");
    }

    void awaitGates(String phase) {
        for (String service : SERVICES) {
            Kernel.await(() -> gate(service), gate -> gate.equals(control.epoch() + "|" + phase));
        }
    }

    /** A formal incident: a new epoch, and every gate fenced. */
    void incident() {
        control.incident();
        incident = control.incidentId();
        awaitGates("FENCED");
    }

    /** The control plane waits for every gate to be ready, then starts reassertion. */
    void reasserting() {
        control.advance("FENCED");
        control.advance("RESTORING");
        awaitGates("REASSERTING");
        control.advance("REASSERTING");
        // Every service asks again within a moment and holds a lease of the new phase.
        pause(1_500);
    }

    void reconciling() {
        control.advance("RECONCILING");
        pause(1_000);
    }

    void reopen() {
        control.reopen();
        awaitGates("OPEN");
        pause(1_000);
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    Response reassert() {
        return kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/reassertions",
                kernel.body("incidentId", incident));
    }

    Response quarantine(List<java.util.Map<String, Object>> findings) {
        return kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                java.util.Map.of("incidentId", incident, "findings", findings));
    }

    Response recoveryRun(ConfigurableApplicationContext reconciliation) {
        Response run = kernel.post(
                Kernel.url(reconciliation),
                Kernel.OPERATIONS,
                "/v1/reconciliation/recovery-runs",
                kernel.body("incidentId", incident, "checkpointSequence", 0));
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        return run;
    }

    static String status(Response run) {
        return run.body().get("run").get("status").asString();
    }

    /** The kinds of the findings that a reconciliation recorded for a wallet. */
    List<String> kinds(ConfigurableApplicationContext reconciliation, UUID wallet) {
        return findings(reconciliation, wallet).stream()
                .map(node -> node.get("kind").asString())
                .toList();
    }

    List<tools.jackson.databind.JsonNode> findings(ConfigurableApplicationContext reconciliation, UUID wallet) {
        return kernel.get(
                        Kernel.url(reconciliation),
                        Kernel.OPERATIONS,
                        "/v1/reconciliation/discrepancies" + kernel.scopeQuery() + "&limit=500")
                .body()
                .get("discrepancies")
                .valueStream()
                .filter(node -> wallet.toString().equals(node.get("walletId").asString()))
                .toList();
    }

    /** Waits until the Wallet serves again after its database was replaced. */
    void awaitWallet() {
        Kernel.await(
                () -> kernel.get(
                                Kernel.url(kernel.wallet),
                                Kernel.TRANSACTIONS,
                                "/internal/v1/wallets/" + UUID.randomUUID() + kernel.scopeQuery())
                        .status(),
                status -> status == 404);
    }

    void awaitLedger() {
        Kernel.await(
                () -> kernel.get(
                                Kernel.url(kernel.ledger),
                                Kernel.TRANSACTIONS,
                                "/internal/v1/journals/" + UUID.randomUUID() + kernel.scopeQuery())
                        .status(),
                status -> status == 404);
    }
}
