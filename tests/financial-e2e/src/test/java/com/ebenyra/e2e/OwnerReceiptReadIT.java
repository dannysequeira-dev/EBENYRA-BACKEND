package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR-024: the owners answer, read only, what they recorded under the original command key. The answer
 * is the stored receipt unchanged, shown only for the operation and the intent that the caller names, and
 * it never writes and is given in every recovery phase.
 */
class OwnerReceiptReadIT {

    private static final String INTENT = Kernel.SYNTHETIC_INTENT;
    private static final String OTHER_INTENT = "6".repeat(64);

    private Kernel kernel;
    private RestoreScenario scenario;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
        if (scenario != null) {
            scenario.reopen();
        }
        kernel.close();
    }

    // ---- Wallet ----

    private String walletPath(UUID wallet, String key, UUID operation, String intent) {
        return "/internal/v1/wallets/" + wallet + "/receipts/" + key + kernel.scopeQuery() + "&operationId=" + operation
                + "&intentHash=" + intent;
    }

    private Response walletReceipt(String token, UUID wallet, String key, UUID operation, String intent) {
        return kernel.get(Kernel.url(kernel.wallet), token, walletPath(wallet, key, operation, intent));
    }

    private Response credit(UUID wallet, String key, UUID operation, String amount) {
        Response response = kernel.post(
                Kernel.url(kernel.wallet),
                TRANSACTIONS,
                "/internal/v1/wallets/" + wallet + "/credits",
                kernel.body(
                        "intentHash",
                        INTENT,
                        "commandKey",
                        key,
                        "operationId",
                        operation,
                        "journalId",
                        UUID.randomUUID(),
                        "amount",
                        amount,
                        "currency",
                        "XTS"));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response;
    }

    private long walletReceiptRows() {
        return Long.parseLong(Databases.value("wallet", "SELECT count(*) FROM command_receipt"));
    }

    @Test
    void theWalletReturnsTheStoredReceiptVerbatimAndReadsNothingIntoTheDatabase() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        Response original = credit(wallet, "c-" + operation, operation, "5.00");
        long receipts = walletReceiptRows();
        String balances = Databases.value("wallet", "SELECT string_agg(version::text, ',') FROM wallet_account");

        Response first = walletReceipt(TRANSACTIONS, wallet, "c-" + operation, operation, INTENT);
        Response second = walletReceipt(TRANSACTIONS, wallet, "c-" + operation, operation, INTENT);

        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        assertThat(first.text("identity")).isEqualTo("MATCH");
        assertThat(first.body().get("receipt")).isEqualTo(original.body());
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(walletReceiptRows()).isEqualTo(receipts);
        assertThat(Databases.value("wallet", "SELECT string_agg(version::text, ',') FROM wallet_account"))
                .isEqualTo(balances);
        assertThat(kernel.balance(wallet)).isEqualTo(new Kernel.Balance("105.00", "0.00"));
    }

    @Test
    void aRecordedDenialIsReturnedAsTheOwnerRecordedIt() {
        UUID wallet = kernel.fundedWallet("10.00");
        UUID operation = UUID.randomUUID();
        Response denied = kernel.post(
                Kernel.url(kernel.wallet),
                TRANSACTIONS,
                "/internal/v1/wallets/" + wallet + "/holds",
                kernel.body(
                        "intentHash",
                        INTENT,
                        "commandKey",
                        "h-" + operation,
                        "operationId",
                        operation,
                        "holdId",
                        UUID.randomUUID(),
                        "amount",
                        "500.00",
                        "currency",
                        "XTS"));
        assertThat(denied.text("status")).isEqualTo("DENIED");

        Response read = walletReceipt(TRANSACTIONS, wallet, "h-" + operation, operation, INTENT);

        assertThat(read.text("identity")).isEqualTo("MATCH");
        assertThat(read.body().get("receipt")).isEqualTo(denied.body());
    }

    @Test
    void anUnknownWalletKeyIsNotFound() {
        UUID wallet = kernel.fundedWallet("1.00");
        Response read = walletReceipt(TRANSACTIONS, wallet, "no-such-key", UUID.randomUUID(), INTENT);
        assertThat(read.status()).as(read.body().toString()).isEqualTo(404);
    }

    @Test
    void aKeyRecordedForAnotherOperationOrIntentOrWalletShowsNoReceipt() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        credit(wallet, "c-" + operation, operation, "5.00");

        for (Response read : List.of(
                walletReceipt(TRANSACTIONS, wallet, "c-" + operation, UUID.randomUUID(), INTENT),
                walletReceipt(TRANSACTIONS, wallet, "c-" + operation, operation, OTHER_INTENT),
                walletReceipt(TRANSACTIONS, UUID.randomUUID(), "c-" + operation, operation, INTENT))) {
            assertThat(read.status()).isEqualTo(200);
            assertThat(read.text("identity")).isEqualTo("MISMATCH");
            assertThat(read.text("operationId")).isEqualTo(operation.toString());
            assertThat(read.text("receipt")).isNull();
        }
    }

    @Test
    void aReceiptOlderThanReceiptIdentitiesIsUnrecordedAndNeverGuessed() {
        UUID wallet = kernel.fundedWallet("1.00");
        Databases.execute(
                "wallet",
                "INSERT INTO command_receipt (tenant_id, book_id, command_key, payload_hash, response) VALUES ('"
                        + kernel.tenant + "', '" + kernel.book + "', 'legacy-key', '" + "a".repeat(64)
                        + "', '{\"status\":\"APPLIED\",\"reason\":null,\"walletId\":\"" + wallet
                        + "\",\"movementId\":null,\"available\":\"1.00\",\"held\":\"0.00\","
                        + "\"currency\":\"XTS\",\"walletVersion\":1}')");

        Response read = walletReceipt(TRANSACTIONS, wallet, "legacy-key", UUID.randomUUID(), INTENT);

        assertThat(read.status()).isEqualTo(200);
        assertThat(read.text("identity")).isEqualTo("UNRECORDED");
        assertThat(read.text("receipt")).isNull();
    }

    @Test
    void onlyTransactionsMayReadAWalletReceipt() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        credit(wallet, "c-" + operation, operation, "5.00");

        assertThat(walletReceipt(Kernel.RECONCILIATION_WALLET, wallet, "c-" + operation, operation, INTENT)
                        .status())
                .isEqualTo(403);
        assertThat(walletReceipt(Kernel.PLAYER_ACCOUNT, wallet, "c-" + operation, operation, INTENT)
                        .status())
                .isEqualTo(403);
        assertThat(walletReceipt(Kernel.RELEASE_MAKER, wallet, "c-" + operation, operation, INTENT)
                        .status())
                .isEqualTo(403);
        assertThat(walletReceipt(null, wallet, "c-" + operation, operation, INTENT)
                        .status())
                .isEqualTo(401);
    }

    @Test
    void theWalletAnswersInEveryRecoveryPhaseAndStillWritesNothing() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        Response original = credit(wallet, "c-" + operation, operation, "5.00");
        scenario = new RestoreScenario(kernel);

        scenario.incident();
        assertFound(wallet, operation, original);
        long receipts = walletReceiptRows();
        scenario.reasserting();
        assertFound(wallet, operation, original);
        scenario.reconciling();
        assertFound(wallet, operation, original);
        assertThat(walletReceiptRows()).isEqualTo(receipts);
    }

    private void assertFound(UUID wallet, UUID operation, Response original) {
        Response read = walletReceipt(TRANSACTIONS, wallet, "c-" + operation, operation, INTENT);
        assertThat(read.status()).as(read.body().toString()).isEqualTo(200);
        assertThat(read.body().get("receipt")).isEqualTo(original.body());
    }

    // ---- Ledger ----

    private String ledgerPath(String key, UUID operation, String intent) {
        return "/internal/v1/journals/by-posting-key/" + key + kernel.scopeQuery() + "&operationId=" + operation
                + "&intentHash=" + intent;
    }

    private Response ledgerReceipt(String token, String key, UUID operation, String intent) {
        return kernel.get(Kernel.url(kernel.ledger), token, ledgerPath(key, operation, intent));
    }

    private Response post(UUID wallet, String key, UUID operation) {
        Response response = kernel.post(
                Kernel.url(kernel.ledger),
                TRANSACTIONS,
                "/internal/v1/journals",
                kernel.body(
                        "intentHash",
                        INTENT,
                        "postingKey",
                        key,
                        "operationId",
                        operation,
                        "currency",
                        "XTS",
                        "lines",
                        List.of(
                                line("SYNTHETIC_FUNDING_CLEARING", "", "D"),
                                line("PLAYER_CASH_LIABILITY", wallet.toString(), "C"))));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response;
    }

    private static Map<String, String> line(String account, String reference, String side) {
        return Map.of("account", account, "accountRef", reference, "side", side, "amount", "5.00");
    }

    private long journals() {
        return Long.parseLong(Databases.value("ledger", "SELECT count(*) FROM journal"));
    }

    @Test
    void theLedgerReturnsTheStoredJournalVerbatimAndWritesNothing() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        Response original = post(wallet, "p-" + operation, operation);
        long before = journals();
        long outbox = Long.parseLong(Databases.value("ledger", "SELECT count(*) FROM outbox_event"));

        Response first = ledgerReceipt(TRANSACTIONS, "p-" + operation, operation, INTENT);
        Response second = ledgerReceipt(TRANSACTIONS, "p-" + operation, operation, INTENT);

        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        assertThat(first.text("identity")).isEqualTo("MATCH");
        assertThat(first.body().get("journal")).isEqualTo(original.body());
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(journals()).isEqualTo(before);
        assertThat(Long.parseLong(Databases.value("ledger", "SELECT count(*) FROM outbox_event")))
                .isEqualTo(outbox);
    }

    @Test
    void anUnknownPostingKeyIsNotFound() {
        Response read = ledgerReceipt(TRANSACTIONS, "no-such-key", UUID.randomUUID(), INTENT);
        assertThat(read.status()).as(read.body().toString()).isEqualTo(404);
    }

    @Test
    void aPostingKeyRecordedForAnotherOperationOrIntentShowsNoJournal() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        post(wallet, "p-" + operation, operation);

        for (Response read : List.of(
                ledgerReceipt(TRANSACTIONS, "p-" + operation, UUID.randomUUID(), INTENT),
                ledgerReceipt(TRANSACTIONS, "p-" + operation, operation, OTHER_INTENT))) {
            assertThat(read.status()).isEqualTo(200);
            assertThat(read.text("identity")).isEqualTo("MISMATCH");
            assertThat(read.text("operationId")).isEqualTo(operation.toString());
            assertThat(read.text("journal")).isNull();
        }
    }

    @Test
    void onlyTransactionsMayReadALedgerReceipt() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        post(wallet, "p-" + operation, operation);

        assertThat(ledgerReceipt(Kernel.RECONCILIATION_LEDGER, "p-" + operation, operation, INTENT)
                        .status())
                .isEqualTo(403);
        assertThat(ledgerReceipt(null, "p-" + operation, operation, INTENT).status())
                .isEqualTo(401);
    }

    @Test
    void theLedgerAnswersInEveryRecoveryPhaseAndStillWritesNothing() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID operation = UUID.randomUUID();
        Response original = post(wallet, "p-" + operation, operation);
        scenario = new RestoreScenario(kernel);

        scenario.incident();
        assertJournalFound(operation, original);
        long before = journals();
        scenario.reasserting();
        assertJournalFound(operation, original);
        scenario.reconciling();
        assertJournalFound(operation, original);
        assertThat(journals()).isEqualTo(before);
    }

    private void assertJournalFound(UUID operation, Response original) {
        Response read = ledgerReceipt(TRANSACTIONS, "p-" + operation, operation, INTENT);
        assertThat(read.status()).as(read.body().toString()).isEqualTo(200);
        assertThat(read.body().get("journal")).isEqualTo(original.body());
    }
}
