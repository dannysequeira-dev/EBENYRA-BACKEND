package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.RECONCILIATION_FREEZE;
import static com.ebenyra.e2e.Kernel.RECOVERY_CHECKER;
import static com.ebenyra.e2e.Kernel.RECOVERY_MAKER;
import static com.ebenyra.e2e.Kernel.RELEASE_CHECKER;
import static com.ebenyra.e2e.Kernel.RELEASE_MAKER;
import static com.ebenyra.e2e.Kernel.REVERSER;
import static com.ebenyra.e2e.Kernel.SYNTHETIC_INTENT;
import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * Characterization of what is written for later readers: every column and payload value of the outbox rows, the stored
 * command receipts of the Wallet, and the verdicts and step receipts of Transactions, compared with the files in
 * {@code goldens/persisted}. A fact, a field or a value that appears, disappears or changes fails here.
 */
class PersistedContractCharacterizationIT {

    private static final String OUTBOX = """
            SELECT row_to_json(t) FROM (SELECT event_type, schema_version, aggregate_type, aggregate_id,
                aggregate_version, tenant_id, book_id, correlation_id, producer, payload,
                published_at IS NULL AS unpublished
            FROM outbox_event WHERE tenant_id = ? ORDER BY sequence) t""";

    private Kernel kernel;
    private ConfigurableApplicationContext reconciliation;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        if (reconciliation != null) {
            reconciliation.close();
        }
        kernel.close();
    }

    private List<JsonNode> rows(String database, String sql) {
        return Databases.rows(database, sql, kernel.tenant).stream()
                .map(kernel.json::readTree)
                .toList();
    }

    private static Response ok(Response response) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response;
    }

    private Response walletPost(String token, UUID walletId, String path, Object body) {
        return ok(kernel.post(Kernel.url(kernel.wallet), token, "/internal/v1/wallets/" + walletId + path, body));
    }

    /** Every kind of effect, refusal and governed action that writes a fact or a receipt. */
    private void everyMoneyFlow() {
        UUID wallet = kernel.openWallet();
        succeeded(kernel.deposit(wallet, "1000.00", key()));

        // Settlements and the reversals of each direction.
        UUID won = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                .id("reservationId");
        UUID win = succeeded(kernel.win(REVERSER, won, "250.00", key())).id("operationId");
        UUID lost = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "40.00", key()))
                .id("reservationId");
        UUID loss = succeeded(kernel.loss(REVERSER, lost, "40.00", key())).id("operationId");
        succeeded(kernel.reverse(REVERSER, win, key()));
        succeeded(kernel.reverse(REVERSER, loss, key()));
        succeeded(kernel.cancel(CASINO, kernel.reserved(wallet, "30.00"), key()));
        UUID withdrawal = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "20.00", key()))
                .id("reservationId");
        succeeded(kernel.payout(withdrawal, key()));

        // Refusals: by the owner, by the bound and by the guard.
        Response denied = kernel.reserve(CASINO, wallet, "CASINO", "9000.00", key());
        assertThat(denied.text("status")).as(denied.body().toString()).isEqualTo("REJECTED");
        assertThat(kernel.reserve(CASINO, wallet, "CASINO", "10000.01", key()).status())
                .isEqualTo(400);
        UUID excluded = kernel.openWallet();
        SyntheticGuard.EXCLUDED_WALLETS.add(excluded);
        assertThat(kernel.deposit(excluded, "1.00", key()).status()).isEqualTo(403);

        // A binding that another operation holds.
        UUID decided = kernel.reserved(wallet, "5.00");
        for (int i = 0; i < 2; i++) {
            walletPost(
                    TRANSACTIONS,
                    wallet,
                    "/holds/" + decided + "/binding",
                    kernel.body("intentHash", SYNTHETIC_INTENT, "commandKey", key(), "operationId", UUID.randomUUID()));
        }

        // Freeze, reaffirmation, a hold denied while frozen, and the governed release.
        walletPost(RECONCILIATION_FREEZE, wallet, "/freeze", kernel.body("reason", "synthetic drift"));
        walletPost(RECONCILIATION_FREEZE, wallet, "/freeze", kernel.body("reason", "synthetic drift again"));
        Response blockedHold = walletPost(
                TRANSACTIONS,
                wallet,
                "/holds",
                kernel.body(
                        "intentHash",
                        SYNTHETIC_INTENT,
                        "commandKey",
                        key(),
                        "operationId",
                        UUID.randomUUID(),
                        "holdId",
                        UUID.randomUUID(),
                        "amount",
                        "1.00",
                        "currency",
                        "XTS"));
        assertThat(blockedHold.text("status")).isEqualTo("DENIED");
        UUID request = walletPost(
                        RELEASE_MAKER, wallet, "/unfreeze-requests", kernel.body("reason", "synthetic evidence"))
                .id("requestId");
        walletPost(RELEASE_CHECKER, wallet, "/unfreeze-approvals", kernel.body("requestId", request));

        // A blocked operation and its governed resumption.
        kernel.walletLink.inject(Mode.CONFLICT, "/credits");
        UUID blocked = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        kernel.walletLink.heal();
        String recovery = "/v1/money/recovery/operations/" + blocked;
        UUID resume = ok(kernel.post(
                        kernel.transactionsUri(),
                        RECOVERY_MAKER,
                        recovery + "/resume-requests",
                        kernel.body("reason", "synthetic")))
                .id("requestId");
        ok(kernel.post(
                kernel.transactionsUri(),
                RECOVERY_CHECKER,
                recovery + "/resume-approvals",
                kernel.body("requestId", resume)));
        kernel.awaitStatus(CASHIER, blocked, "SUCCEEDED");
    }

    @Test
    void factsAndReceiptsOfEveryMoneyFlow() {
        Goldens golden = new Goldens("persisted/money-flows");
        everyMoneyFlow();

        golden.add("transactions outbox", rows("transactions", OUTBOX));
        golden.add("wallet outbox", rows("wallet", OUTBOX));
        golden.add("ledger outbox", rows("ledger", OUTBOX));
        golden.add("wallet command receipts", rows("wallet", """
                SELECT row_to_json(t) FROM (SELECT command_key, payload_hash, operation_id, intent_hash,
                    response::jsonb AS response
                FROM command_receipt WHERE tenant_id = ?) t"""), "");
        golden.add("transactions intent decisions", rows("transactions", """
                SELECT row_to_json(t) FROM (SELECT caller, type, idempotency_key, payload_hash, outcome, http_status,
                    code, message
                FROM intent_decision WHERE tenant_id = ?) t"""), "");
        golden.add("transactions step receipts", rows("transactions", """
                SELECT row_to_json(t) FROM (SELECT s.operation_id, s.step, s.reference, s.lease_epoch
                FROM step_receipt s JOIN money_operation o ON o.id = s.operation_id
                WHERE o.tenant_id = ?) t"""), "");

        // The document must hold every fact type of the three owners, or it proves less than it says.
        assertThat(rows("wallet", OUTBOX).stream()
                        .map(row -> row.get("event_type").asString()))
                .contains(
                        "WalletBalanceChanged",
                        "FundsReserved",
                        "ReservationCaptured",
                        "FundsReleased",
                        "WalletFrozen",
                        "WalletFreezeReaffirmed",
                        "WalletUnfrozen");
        assertThat(rows("ledger", OUTBOX).stream()
                        .map(row -> row.get("event_type").asString()))
                .contains("JournalPosted", "JournalReversed");
        assertThat(rows("transactions", OUTBOX).stream()
                        .map(row -> row.get("event_type").asString()))
                .contains("MoneyOperationCommitted", "MoneyOperationRejected", "MoneyOperationRecoveryResumed");
        golden.verify();
    }

    @Test
    void factsOfReconciliation() {
        Goldens golden = new Goldens("persisted/reconciliation");
        Databases.fresh("reconciliation");
        reconciliation = kernel.startReconciliation();
        UUID wallet = kernel.fundedWallet("100.00");
        ok(kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body()));
        // A journal that no movement explains.
        ok(kernel.post(
                Kernel.url(kernel.ledger),
                TRANSACTIONS,
                "/internal/v1/journals",
                kernel.body(
                        "postingKey",
                        key(),
                        "operationId",
                        UUID.randomUUID(),
                        "currency",
                        "XTS",
                        "intentHash",
                        SYNTHETIC_INTENT,
                        "lines",
                        List.of(
                                java.util.Map.of(
                                        "account",
                                        "SYNTHETIC_FUNDING_CLEARING",
                                        "accountRef",
                                        "",
                                        "side",
                                        "D",
                                        "amount",
                                        "3.00"),
                                java.util.Map.of(
                                        "account",
                                        "PLAYER_CASH_LIABILITY",
                                        "accountRef",
                                        wallet.toString(),
                                        "side",
                                        "C",
                                        "amount",
                                        "3.00")))));
        ok(kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body()));

        golden.add("reconciliation outbox", rows("reconciliation", OUTBOX));
        golden.add("wallet outbox", rows("wallet", OUTBOX));
        golden.verify();
    }
}
