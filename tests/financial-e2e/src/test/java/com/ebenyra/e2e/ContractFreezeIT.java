package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.REVERSER;
import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.e2e.Kernel.Response;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * Characterization of every persisted and published format. Rows written by one version of a service
 * are read, replayed and recovered by the next, so a change here is a compatibility change and not a
 * refactoring.
 */
class ContractFreezeIT {

    private static final String XTS = "XTS";

    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;

    private static UUID wallet;
    private static Response deposit;
    private static Response reserve;
    private static Response win;
    private static Response cancelled;
    private static Response cancel;
    private static Response reversal;

    @BeforeAll
    static void runEveryFlowOnce() throws IOException {
        kernel = new Kernel();
        reconciliation = kernel.startReconciliation();
        wallet = kernel.openWallet();
        deposit = succeeded(kernel.deposit(wallet, "1000.00", key()));
        reserve = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()));
        win = succeeded(kernel.win(REVERSER, reserve.id("reservationId"), "250.00", key()));
        cancelled = succeeded(kernel.reserve(CASINO, wallet, "CASINO", "40.00", key()));
        cancel = succeeded(kernel.cancel(CASINO, cancelled.id("reservationId"), key()));
        reversal = succeeded(kernel.reverse(REVERSER, win.id("operationId"), key()));
    }

    @AfterAll
    static void stopServices() {
        reconciliation.close();
        kernel.close();
    }

    /** Every column of every row, as text, joined with {@code |}. */
    private static List<String> rows(String database, String sql, Object... parameters) {
        try (Connection connection = Kernel.connect(database, database + "_owner");
                var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                List<String> rows = new ArrayList<>();
                while (result.next()) {
                    List<String> columns = new ArrayList<>();
                    for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                        columns.add(result.getString(i));
                    }
                    rows.add(String.join("|", columns));
                }
                return rows;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String operationHash(Response operation) {
        return rows("transactions", "SELECT payload_hash FROM money_operation WHERE id = ?", id(operation))
                .getFirst();
    }

    private static UUID id(Response operation) {
        return operation.id("operationId");
    }

    private static String receiptHash(Response operation, String step) {
        return rows(
                        "wallet",
                        "SELECT payload_hash FROM command_receipt WHERE command_key = ?",
                        id(operation) + ":" + step)
                .getFirst();
    }

    @Test
    void moneyIntentHashesKeepTheirInputs() {
        UUID reservation = reserve.id("reservationId");
        assertThat(operationHash(deposit)).isEqualTo(RequestHash.of("DEPOSIT", wallet, XTS, 100_000L));
        assertThat(operationHash(reserve)).isEqualTo(RequestHash.of("RESERVE", wallet, "CASINO", XTS, 10_000L));
        assertThat(operationHash(win))
                .isEqualTo(RequestHash.of("FINALIZE_WIN", reservation, XTS, 10_000L, 25_000L, 0L));
        assertThat(operationHash(cancel))
                .isEqualTo(RequestHash.of("CANCEL", cancelled.id("reservationId"), XTS, 0L, 0L, 0L));
        assertThat(operationHash(reversal)).isEqualTo(RequestHash.of("REVERSE", id(win), "synthetic correction"));
    }

    @Test
    void walletCommandKeysAndHashesKeepTheirInputs() {
        UUID reservation = reserve.id("reservationId");
        UUID released = cancelled.id("reservationId");
        assertThat(receiptHash(reserve, "WALLET_HOLD"))
                .isEqualTo(RequestHash.of("hold", wallet, id(reserve), reservation, XTS, 10_000L));
        assertThat(receiptHash(win, "WALLET_BIND")).isEqualTo(RequestHash.of("bind", wallet, reservation, id(win)));
        assertThat(receiptHash(win, "WALLET_CAPTURE"))
                .isEqualTo(RequestHash.of(
                        "capture", wallet, reservation, id(win), win.id("journalId"), XTS, 10_000L, 0L, 25_000L));
        assertThat(receiptHash(cancel, "WALLET_RELEASE"))
                .isEqualTo(RequestHash.of("release", wallet, released, id(cancel)));
        assertThat(receiptHash(deposit, "WALLET_CREDIT"))
                .isEqualTo(RequestHash.of("credit", wallet, id(deposit), deposit.id("journalId"), XTS, 100_000L));
    }

    @Test
    void walletReceiptsKeepTheirDocumentShape() {
        String receipt = rows(
                        "wallet",
                        "SELECT response FROM command_receipt WHERE command_key = ?",
                        id(reserve) + ":WALLET_HOLD")
                .getFirst();
        assertThat(fields(kernel.json.readTree(receipt)))
                .containsExactly(
                        "available", "currency", "held", "movementId", "reason", "status", "walletId", "walletVersion");
    }

    @Test
    void ledgerPostingKeysLinesAndHashesKeepTheirInputs() {
        assertThat(journalLines(deposit, "LEDGER_POST"))
                .containsExactly(
                        "SYNTHETIC_FUNDING_CLEARING||D|100000", "PLAYER_CASH_LIABILITY|" + wallet + "|C|100000");
        assertPostHash(deposit, "LEDGER_POST");
        assertPostHash(win, "LEDGER_POST");
        assertThat(rows(
                        "ledger",
                        "SELECT payload_hash FROM journal WHERE posting_key = ?",
                        id(reversal) + ":LEDGER_REVERSE"))
                .containsExactly(RequestHash.of("reverse", id(reversal), win.id("journalId")));
    }

    private static List<String> journalLines(Response operation, String step) {
        return rows("ledger", """
                SELECT l.account, l.account_ref, l.side, l.amount_minor FROM journal_line l
                JOIN journal j ON j.id = l.journal_id WHERE j.posting_key = ? ORDER BY l.line_no""", id(operation) + ":" + step);
    }

    private static void assertPostHash(Response operation, String step) {
        List<String> lines = journalLines(operation, step);
        List<Object> inputs = new ArrayList<>(List.of("post", id(operation), XTS, lines.size()));
        for (String line : lines) {
            inputs.addAll(List.of(line.split("\\|", -1)));
        }
        assertThat(rows("ledger", "SELECT payload_hash FROM journal WHERE posting_key = ?", id(operation) + ":" + step))
                .containsExactly(RequestHash.of(inputs.toArray()));
    }

    /** Type, aggregate type, aggregate version and payload keys, in publication order. */
    private static List<String> facts(String database, UUID aggregate) {
        return rows(database, """
                SELECT event_type, aggregate_type, aggregate_version,
                    (SELECT string_agg(k, ',' ORDER BY k) FROM jsonb_object_keys(payload) k), schema_version
                FROM outbox_event WHERE aggregate_id = ? ORDER BY sequence""", aggregate);
    }

    @Test
    void outboxFactsKeepTheirNamesVersionsAndPayloads() {
        List<String> walletFacts = facts("wallet", wallet);
        assertThat(walletFacts)
                .startsWith(
                        "WalletBalanceChanged|Wallet|1|currency,operationId|1",
                        "FundsReserved|Wallet|2|currency,operationId|1",
                        "ReservationCaptured|Wallet|3|currency,operationId|1",
                        "FundsReserved|Wallet|4|currency,operationId|1",
                        "FundsReleased|Wallet|5|currency,operationId|1");
        assertThat(facts("ledger", win.id("journalId")))
                .containsExactly("JournalPosted|Journal|1|currency,operationId|1");
        assertThat(facts("ledger", reversal.id("journalId")))
                .containsExactly("JournalReversed|Journal|1|currency,operationId|1");
        assertThat(facts("transactions", id(win)))
                .containsExactly("MoneyOperationCommitted|MoneyOperation|1|currency,type|1");
    }

    private static List<String> fields(JsonNode node) {
        return List.copyOf(new TreeSet<>(node.propertyNames()));
    }

    @Test
    void responsesKeepTheirExactFieldSets() {
        assertThat(fields(reserve.body()))
                .containsExactly(
                        "amount",
                        "currency",
                        "journalId",
                        "operationId",
                        "reason",
                        "recoveryBlocked",
                        "reservationId",
                        "reservationState",
                        "status",
                        "type",
                        "walletId");
        String scope = kernel.scopeQuery();
        Response view = kernel.get(Kernel.url(kernel.wallet), TRANSACTIONS, "/internal/v1/wallets/" + wallet + scope);
        assertThat(fields(view.body()))
                .containsExactly("asOf", "available", "currency", "held", "playerRef", "version", "walletId");
        Response audit = kernel.get(
                Kernel.url(kernel.wallet),
                Kernel.RECONCILIATION_WALLET,
                "/internal/v1/wallets/" + wallet + "/audit" + scope);
        assertThat(fields(audit.body()))
                .containsExactly(
                        "available", "currency", "held", "movements", "nextAfter", "status", "version", "walletId");
        assertThat(fields(audit.body().get("movements").get(0)))
                .containsExactly("amount", "journalId", "kind", "operationId");
        Response journal = kernel.get(
                Kernel.url(kernel.ledger), TRANSACTIONS, "/internal/v1/journals/" + win.id("journalId") + scope);
        assertThat(fields(journal.body()))
                .containsExactly("currency", "journalId", "lines", "operationId", "reversalOf");
        assertThat(fields(journal.body().get("lines").get(0)))
                .containsExactly("account", "accountRef", "amount", "side");
        Response run = kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body());
        assertThat(fields(run.body()))
                .containsExactly(
                        "consistent",
                        "discrepant",
                        "finishedAt",
                        "inFlight",
                        "inconclusive",
                        "orphanAccounts",
                        "runId",
                        "startedAt",
                        "status",
                        "walletsChecked");
        assertThat(facts("reconciliation", run.id("runId")))
                .containsExactly("ReconciliationPassed|ReconciliationRun|1|discrepantWallets,orphanAccounts,status|1");
        Response missing = kernel.get(
                Kernel.url(kernel.wallet), TRANSACTIONS, "/internal/v1/wallets/" + UUID.randomUUID() + scope);
        assertThat(fields(missing.body())).containsExactly("code", "correlationId", "message", "retryable");
    }

    private static void assertCode(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).isEqualTo(code);
    }

    private static Response postJournal(String postingKey, List<Map<String, String>> lines) {
        return kernel.post(
                Kernel.url(kernel.ledger),
                TRANSACTIONS,
                "/internal/v1/journals",
                kernel.body(
                        "postingKey",
                        postingKey,
                        "operationId",
                        UUID.randomUUID(),
                        "currency",
                        XTS,
                        "lines",
                        lines,
                        "intentHash",
                        Kernel.SYNTHETIC_INTENT));
    }

    private static Map<String, String> line(String account, String ref, String side, String amount) {
        return Map.of("account", account, "accountRef", ref, "side", side, "amount", amount);
    }

    /** Which error wins when several apply is part of the contract. */
    @Test
    void journalValidationReportsTheSameErrorFirst() {
        Map<String, String> debit = line("SYNTHETIC_FUNDING_CLEARING", "", "D", "1.00");
        Map<String, String> credit = line("PLAYER_CASH_LIABILITY", wallet.toString(), "C", "2.00");

        assertCode(postJournal("bad key", List.of(debit)), 400, "INVALID_JOURNAL");
        assertCode(
                postJournal("bad key", List.of(debit, line("NOT_AN_ACCOUNT", "", "C", "x"))), 400, "INVALID_REQUEST");
        assertCode(
                postJournal("bad key", List.of(debit, line("PLAYER_CASH_LIABILITY", "", "C", "-1.00"))),
                400,
                "INVALID_AMOUNT");
        assertCode(
                postJournal("bad key", List.of(debit, line("PLAYER_CASH_LIABILITY", "", "C", "1.00"))),
                400,
                "INVALID_JOURNAL");
        assertCode(postJournal("bad key", List.of(debit, credit)), 400, "UNBALANCED_JOURNAL");
        assertCode(
                postJournal("bad key", List.of(debit, line("PLAYER_CASH_LIABILITY", wallet.toString(), "C", "1.00"))),
                400,
                "INVALID_COMMAND_KEY");
    }

    /** A balanced journal that touches no player account, so reconciliation never sees it. */
    private static List<Map<String, String>> houseLines(String amount) {
        return List.of(
                line("SYNTHETIC_FUNDING_CLEARING", "", "D", amount),
                line("GAMING_STAKES", "contract-freeze", "C", amount));
    }

    private static Response reverseJournal(UUID journalId, String postingKey, UUID operationId) {
        return kernel.post(
                Kernel.url(kernel.ledger),
                TRANSACTIONS,
                "/internal/v1/journals/" + journalId + "/reversal",
                kernel.body(
                        "postingKey", postingKey, "operationId", operationId, "intentHash", Kernel.SYNTHETIC_INTENT));
    }

    @Test
    void journalResponsesKeepTextCurrencyAndFullScaleAmounts() {
        Response posted = postJournal("freeze-shape-" + UUID.randomUUID(), houseLines("5"));
        assertThat(posted.status()).as(posted.body().toString()).isEqualTo(200);
        assertThat(posted.body().get("currency").toString()).isEqualTo("\"XTS\"");
        assertThat(posted.body().get("reversalOf").isNull()).isTrue();
        JsonNode clearing = posted.body().get("lines").get(0);
        assertThat(clearing.get("accountRef").toString()).isEqualTo("\"\"");
        assertThat(clearing.get("amount").toString()).isEqualTo("\"5.00\"");
        assertThat(clearing.get("side").toString()).isEqualTo("\"D\"");
    }

    @Test
    void reversalValidationReportsTheSameErrorFirst() {
        assertCode(reverseJournal(UUID.randomUUID(), "bad key", UUID.randomUUID()), 404, "NOT_FOUND");
        UUID original = postJournal("freeze-original-" + UUID.randomUUID(), houseLines("2.00"))
                .id("journalId");
        assertCode(reverseJournal(original, "bad key", UUID.randomUUID()), 400, "INVALID_COMMAND_KEY");
        UUID mirrored = reverseJournal(original, "freeze-reversal-" + UUID.randomUUID(), UUID.randomUUID())
                .id("journalId");
        assertCode(reverseJournal(mirrored, "bad key", UUID.randomUUID()), 409, "NOT_REVERSIBLE");
        assertCode(
                reverseJournal(original, "freeze-again-" + UUID.randomUUID(), UUID.randomUUID()),
                409,
                "DUPLICATE_EFFECT");
    }

    @Test
    void aLedgerReplayReturnsTheStoredJournalAndRefusesAnotherPayload() {
        String postingKey = "freeze-replay-" + UUID.randomUUID();
        Map<String, Object> request = kernel.body(
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "postingKey",
                postingKey,
                "operationId",
                UUID.randomUUID(),
                "currency",
                XTS,
                "lines",
                houseLines("3.00"));
        Response first = kernel.post(Kernel.url(kernel.ledger), TRANSACTIONS, "/internal/v1/journals", request);
        Response replay = kernel.post(Kernel.url(kernel.ledger), TRANSACTIONS, "/internal/v1/journals", request);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(facts("ledger", first.id("journalId"))).hasSize(1);
        assertCode(postJournal(postingKey, houseLines("4.00")), 409, "IDEMPOTENCY_CONFLICT");
    }

    @Test
    void positionResponsesKeepTheirFieldSetsAndLimits() {
        String scope = kernel.scopeQuery();
        String positions = "/internal/v1/positions/player-cash";
        Response position =
                kernel.get(Kernel.url(kernel.ledger), TRANSACTIONS, positions + "/" + wallet + scope + "&currency=XTS");
        assertThat(fields(position.body())).containsExactly("balance", "currency", "walletId");
        Response references = kernel.get(Kernel.url(kernel.ledger), TRANSACTIONS, positions + scope);
        assertThat(fields(references.body())).containsExactly("references");
        assertThat(fields(references.body().get("references").get(0))).containsExactly("accountRef", "currency");
        Response journals = kernel.get(
                Kernel.url(kernel.ledger),
                TRANSACTIONS,
                positions + "/" + wallet + "/journals" + scope + "&currency=XTS&limit=1");
        assertThat(fields(journals.body())).containsExactly("journals", "nextAfter");
        assertThat(fields(journals.body().get("journals").get(0)))
                .containsExactly("credit", "debit", "journalId", "operationId");
        for (String limit : List.of("0", "1001")) {
            assertCode(
                    kernel.get(Kernel.url(kernel.ledger), TRANSACTIONS, positions + scope + "&limit=" + limit),
                    400,
                    "INVALID_REQUEST");
        }
    }

    /** The first failing check decides the answer, so the order of checks is part of the contract. */
    @Test
    void moneyValidationPrecedenceIsStable() {
        // The amount is parsed before the deposit permission is checked.
        assertCode(
                kernel.money(
                        CASINO,
                        "/deposits",
                        kernel.body("idempotencyKey", key(), "walletId", wallet, "amount", "1.001", "currency", XTS)),
                400,
                "INVALID_SCALE");
        // A missing product is reported before the permission that depends on it.
        assertCode(
                kernel.money(
                        CASHIER,
                        "/reservations",
                        kernel.body("idempotencyKey", key(), "walletId", wallet, "amount", "1.00", "currency", XTS)),
                400,
                "INVALID_REQUEST");
        // An unknown reservation is reported before any permission.
        assertCode(kernel.cancel(CASHIER, UUID.randomUUID(), "short"), 404, "NOT_FOUND");
        // A missing request identifier is reported before the scope.
        assertCode(
                kernel.post(
                        Kernel.url(kernel.transactions),
                        Kernel.RECOVERY_CHECKER,
                        "/v1/money/recovery/operations/" + UUID.randomUUID() + "/resume-approvals",
                        kernel.body("tenantId", UUID.randomUUID())),
                400,
                "INVALID_REQUEST");
    }

    private static List<String> verdict(String idempotencyKey) {
        return rows(
                "transactions",
                "SELECT outcome, http_status, code, message IS NULL FROM intent_decision WHERE idempotency_key = ?",
                idempotencyKey);
    }

    @Test
    void verdictsKeepTheirStoredShapeAndAreReplayedAsFinal() {
        String aboveBound = key();
        String excluded = key();
        String accepted = key();
        UUID blocked = kernel.openWallet();
        SyntheticGuard.EXCLUDED_WALLETS.add(blocked);

        assertCode(kernel.reserve(CASINO, wallet, "CASINO", "10000.01", aboveBound), 400, "AMOUNT_ABOVE_MAXIMUM");
        assertCode(kernel.deposit(blocked, "1.00", excluded), 403, "DENIED");
        succeeded(kernel.deposit(kernel.openWallet(), "1.00", accepted));

        assertThat(verdict(aboveBound)).containsExactly("DENIED|400|AMOUNT_ABOVE_MAXIMUM|f");
        assertThat(verdict(excluded)).containsExactly("DENIED|403|DENIED|f");
        assertThat(verdict(accepted)).containsExactly("ACCEPTED|null|null|t");
        Response replayed = kernel.deposit(blocked, "1.00", excluded);
        assertCode(replayed, 403, "DENIED");
        assertThat(replayed.body().get("retryable").asBoolean()).isFalse();
    }

    @Test
    void aDecisionOnAPendingReservationIsRetryable() {
        UUID holder = kernel.fundedWallet("10.00");
        kernel.walletLink.inject(FaultProxy.Mode.NOT_DELIVERED, "/holds");
        UUID reservation;
        try {
            reservation = Kernel.pending(kernel.reserve(CASINO, holder, "CASINO", "1.00", key()))
                    .id("reservationId");
            Response early = kernel.cancel(CASINO, reservation, key());
            assertCode(early, 409, "RESERVATION_PENDING");
            assertThat(early.body().get("retryable").asBoolean()).isTrue();
        } finally {
            kernel.walletLink.heal();
        }
        Kernel.await(
                () -> rows("transactions", "SELECT state FROM reservation WHERE reservation_id = ?", reservation),
                List.of("RESERVED")::equals);
        succeeded(kernel.cancel(CASINO, reservation, key()));
    }

    private static List<String> receipts(UUID operation) {
        return rows(
                "transactions",
                "SELECT step, reference, lease_epoch FROM step_receipt WHERE operation_id = ? ORDER BY recorded_at",
                operation);
    }

    @Test
    void stepReceiptsKeepTheirReferences() {
        List<String> movements = rows("wallet", "SELECT id FROM wallet_movement WHERE operation_id = ?", id(deposit));
        assertThat(receipts(id(deposit)))
                .containsExactly(
                        "WALLET_VERIFY|" + wallet + "|1",
                        "LEDGER_POST|" + deposit.id("journalId") + "|1",
                        "WALLET_CREDIT|" + movements.getFirst() + "|1");
    }

    @Test
    void settlementJournalLinesKeepTheirOrder() {
        UUID holder = kernel.fundedWallet("500.00");
        String cash = "PLAYER_CASH_LIABILITY|" + holder;
        UUID stake = kernel.reserved(holder, "10.00");
        Response won = succeeded(kernel.win(CASINO, stake, "25.00", key()));
        Response lost = succeeded(kernel.loss(CASINO, kernel.reserved(holder, "7.00"), "7.00", key()));
        UUID withdrawal = succeeded(kernel.reserve(CASHIER, holder, "CASHIER_WITHDRAWAL", "3.00", key()))
                .id("reservationId");
        Response paid = succeeded(kernel.payout(withdrawal, key()));

        assertThat(journalLines(won, "LEDGER_POST"))
                .containsExactly(
                        cash + "|D|1000",
                        "GAMING_STAKES|CASINO|C|1000",
                        "GAMING_PAYOUTS|CASINO|D|2500",
                        cash + "|C|2500");
        assertThat(journalLines(lost, "LEDGER_POST")).containsExactly(cash + "|D|700", "GAMING_STAKES|CASINO|C|700");
        assertThat(journalLines(paid, "LEDGER_POST"))
                .containsExactly(cash + "|D|300", "SYNTHETIC_FUNDING_CLEARING||C|300");
    }

    @Test
    void reversalCommandsKeepTheirInputsForEveryNetDirection() {
        UUID holder = kernel.fundedWallet("1000.00");
        UUID lostStake = succeeded(kernel.reserve(REVERSER, holder, "CASINO", "100.00", key()))
                .id("reservationId");
        Response loss = succeeded(kernel.loss(REVERSER, lostStake, "100.00", key()));
        UUID pushStake = succeeded(kernel.reserve(REVERSER, holder, "CASINO", "50.00", key()))
                .id("reservationId");
        Response push = succeeded(kernel.win(REVERSER, pushStake, "50.00", key()));

        // The win reversed in the shared flows takes funds back, so it holds before it reverses.
        assertThat(receiptHash(reversal, "WALLET_HOLD"))
                .isEqualTo(RequestHash.of("hold", wallet, id(reversal), id(reversal), XTS, 15_000L));
        assertThat(receiptHash(reversal, "WALLET_CAPTURE"))
                .isEqualTo(RequestHash.of(
                        "capture", wallet, id(reversal), id(reversal), reversal.id("journalId"), XTS, 15_000L, 0L, 0L));
        Response refund = succeeded(kernel.reverse(REVERSER, loss.id("operationId"), key()));
        assertThat(receiptHash(refund, "WALLET_CREDIT"))
                .isEqualTo(RequestHash.of("credit", holder, id(refund), refund.id("journalId"), XTS, 10_000L));
        Response even = succeeded(kernel.reverse(REVERSER, push.id("operationId"), key()));
        assertThat(receipts(id(even))).singleElement().asString().startsWith("LEDGER_REVERSE|");
    }

    @Test
    void aRefusedIntentPublishesARejectedFact() {
        Response refused = kernel.reserve(CASINO, kernel.openWallet(), "CASINO", "1.00", key());
        assertThat(refused.text("status")).as(refused.body().toString()).isEqualTo("REJECTED");
        assertThat(facts("transactions", id(refused)))
                .containsExactly("MoneyOperationRejected|MoneyOperation|1|currency,type|1");
    }

    @Test
    void theFinishedCounterKeepsItsTags() {
        assertThat(kernel.transactions
                        .getBean(MeterRegistry.class)
                        .find("ebenyra.money.operations.finished")
                        .tags("type", "DEPOSIT", "status", "SUCCEEDED")
                        .counter())
                .isNotNull();
    }

    @Test
    void aRefusalThatRollsBackRecordsNoReceipt() {
        UUID unknown = UUID.randomUUID();
        String commandKey = "frozen-format-" + unknown;
        Response response = kernel.post(
                Kernel.url(kernel.wallet),
                TRANSACTIONS,
                "/internal/v1/wallets/" + unknown + "/holds",
                kernel.body(
                        "intentHash",
                        Kernel.SYNTHETIC_INTENT,
                        "commandKey",
                        commandKey,
                        "operationId",
                        UUID.randomUUID(),
                        "holdId",
                        UUID.randomUUID(),
                        "amount",
                        "1.00",
                        "currency",
                        XTS));

        assertCode(response, 404, "NOT_FOUND");
        assertThat(rows("wallet", "SELECT 1 FROM command_receipt WHERE command_key = ?", commandKey))
                .isEmpty();
    }

    @Test
    void aDecisionOutsideItsProductIsRefusedBeforeAnythingElse() {
        UUID withdrawal = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "1.00", key()))
                .id("reservationId");

        assertCode(kernel.win(CASHIER, withdrawal, "0.00", "short"), 400, "PRODUCT_NOT_ALLOWED");
        succeeded(kernel.cancel(CASHIER, withdrawal, key()));
    }

    /** Dashboards and alerts depend on these names. */
    @Test
    void metricNamesAreStable() {
        List<String> names = new ArrayList<>();
        kernel.transactions
                .getBean(MeterRegistry.class)
                .getMeters()
                .forEach(meter -> names.add(meter.getId().getName()));
        assertThat(names)
                .contains(
                        "ebenyra.money.operations.pending",
                        "ebenyra.money.operations.blocked",
                        "ebenyra.money.operations.oldest.pending.seconds",
                        "ebenyra.money.operations.finished");
        List<String> reconciliationNames = new ArrayList<>();
        reconciliation
                .getBean(MeterRegistry.class)
                .getMeters()
                .forEach(meter -> reconciliationNames.add(meter.getId().getName()));
        assertThat(reconciliationNames).contains("ebenyra.reconciliation.discrepant.wallets");
    }
}
