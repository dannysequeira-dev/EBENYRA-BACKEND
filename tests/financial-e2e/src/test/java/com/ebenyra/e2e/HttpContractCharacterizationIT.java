package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.LIFT_OPERATOR;
import static com.ebenyra.e2e.Kernel.LIFT_READER_OTHER;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.OTHER_TENANT_CASINO;
import static com.ebenyra.e2e.Kernel.PLAYER_ACCOUNT;
import static com.ebenyra.e2e.Kernel.RECONCILIATION_FREEZE;
import static com.ebenyra.e2e.Kernel.RECONCILIATION_LEDGER;
import static com.ebenyra.e2e.Kernel.RECONCILIATION_TRANSACTIONS;
import static com.ebenyra.e2e.Kernel.RECONCILIATION_WALLET;
import static com.ebenyra.e2e.Kernel.RECOVERY_CHECKER;
import static com.ebenyra.e2e.Kernel.RECOVERY_MAKER;
import static com.ebenyra.e2e.Kernel.RELEASE_CHECKER;
import static com.ebenyra.e2e.Kernel.RELEASE_MAKER;
import static com.ebenyra.e2e.Kernel.RESTORE_ALL_OPERATOR;
import static com.ebenyra.e2e.Kernel.RESTORE_OPERATOR;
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
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Characterization of the externally visible HTTP behaviour of Wallet, Ledger, Transactions and Reconciliation: status
 * and complete body of every success and of every error that can be reached from outside, compared with the files in
 * {@code goldens/http}. It states nothing about how a service is built, so it must pass unchanged while the code moves.
 *
 * <p>Every test has its own services and its own tenant and book, so that no document depends on another test.
 */
class HttpContractCharacterizationIT {

    private static final String XTS = "XTS";
    private static final String WALLETS = "/internal/v1/wallets";
    private static final String JOURNALS = "/internal/v1/journals";
    private static final String POSITIONS = "/internal/v1/positions/player-cash";
    private static final String RUNS = "/v1/reconciliation/runs";
    private static final String RECOVERY_RUNS = "/v1/reconciliation/recovery-runs";
    private static final String MONEY = "/v1/money";

    private final TestControlPlane control = TestControlPlane.shared();
    private Kernel kernel;
    private ConfigurableApplicationContext reconciliation;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
        control.reachable(true);
        control.answerEvidenceWith(200);
        control.answerTicketsWith(200);
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        if (!control.phase().equals("OPEN")) {
            new RestoreScenario(kernel).reopen();
        }
        if (reconciliation != null) {
            reconciliation.close();
        }
        kernel.close();
    }

    // ---- Requests ----

    private URI wallet() {
        return Kernel.url(kernel.wallet);
    }

    private URI ledger() {
        return Kernel.url(kernel.ledger);
    }

    private URI money() {
        return kernel.transactionsUri();
    }

    private URI reconciliationUri() {
        return Kernel.url(reconciliation);
    }

    private String scope() {
        return kernel.scopeQuery();
    }

    /** Pairs of name and value on top of the scope of the test; a null value removes the field. */
    private Map<String, Object> body(Object... pairs) {
        Map<String, Object> body = kernel.body(pairs);
        body.values().removeIf(value -> value == null);
        return body;
    }

    private static Map<String, Object> with(Map<String, Object> base, String field, Object value) {
        Map<String, Object> copy = new HashMap<>(base);
        if (value == null) {
            copy.remove(field);
        } else {
            copy.put(field, value);
        }
        return copy;
    }

    private Map<String, String> epochHeader(long epoch) {
        return Map.of("Ebenyra-Recovery-Epoch", Long.toString(epoch));
    }

    private Map<String, String> modeHeader(String mode) {
        return Map.of("Ebenyra-Recovery-Epoch", Long.toString(control.epoch()), "Ebenyra-Recovery-Mode", mode);
    }

    private Map<String, Object> hold(UUID holdId, String amount) {
        return body(
                "intentHash",
                SYNTHETIC_INTENT,
                "commandKey",
                key(),
                "operationId",
                UUID.randomUUID(),
                "holdId",
                holdId,
                "amount",
                amount,
                "currency",
                XTS);
    }

    private Map<String, Object> decision() {
        return body("intentHash", SYNTHETIC_INTENT, "commandKey", key(), "operationId", UUID.randomUUID());
    }

    private Map<String, Object> capture(String capture, String release, String credit) {
        return with(
                with(
                        with(
                                with(with(decision(), "journalId", UUID.randomUUID()), "capture", capture),
                                "release",
                                release),
                        "credit",
                        credit),
                "currency",
                XTS);
    }

    private Map<String, Object> credit(String amount) {
        return with(with(with(decision(), "journalId", UUID.randomUUID()), "amount", amount), "currency", XTS);
    }

    private Response walletPost(String path, Object body) {
        return kernel.post(wallet(), TRANSACTIONS, WALLETS + path, body);
    }

    private Response walletGet(String token, String path) {
        return kernel.get(wallet(), token, WALLETS + path);
    }

    private static Map<String, String> line(String account, String ref, String side, String amount) {
        Map<String, String> line = new HashMap<>();
        line.put("account", account);
        line.put("accountRef", ref);
        line.put("side", side);
        line.put("amount", amount);
        return line;
    }

    private static List<Map<String, String>> balanced(UUID walletRef, String amount) {
        return List.of(
                line("SYNTHETIC_FUNDING_CLEARING", "", "D", amount),
                line("PLAYER_CASH_LIABILITY", walletRef.toString(), "C", amount));
    }

    private Map<String, Object> journal(List<?> lines) {
        return body(
                "postingKey",
                key(),
                "operationId",
                UUID.randomUUID(),
                "currency",
                XTS,
                "lines",
                lines,
                "intentHash",
                SYNTHETIC_INTENT);
    }

    private Response post(Map<String, Object> journal) {
        return kernel.post(ledger(), TRANSACTIONS, JOURNALS, journal);
    }

    private Response reverseJournal(Object journalId, Map<String, Object> body) {
        return kernel.post(ledger(), TRANSACTIONS, JOURNALS + "/" + journalId + "/reversal", body);
    }

    private Map<String, Object> posting() {
        return body("postingKey", key(), "operationId", UUID.randomUUID(), "intentHash", SYNTHETIC_INTENT);
    }

    private Response moneyPost(String token, String path, Object body) {
        return kernel.post(money(), token, MONEY + path, body);
    }

    private Map<String, Object> intent(UUID walletId, String amount) {
        return body("idempotencyKey", key(), "walletId", walletId, "amount", amount, "currency", XTS);
    }

    private Map<String, Object> reservation(UUID walletId, String product, String amount) {
        return with(intent(walletId, amount), "product", product);
    }

    // ---- Wallet ----

    @Test
    void walletApi() {
        Goldens golden = new Goldens("http/wallet");
        UUID player = UUID.randomUUID();
        Map<String, Object> open = body("playerRef", player, "currency", XTS);
        Response opened = kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, open);
        golden.http("open: created", 200, null, opened);
        UUID id = opened.id("walletId");
        golden.http("open: again", 200, null, kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, open));
        golden.http(
                "open: no player",
                400,
                "INVALID_REQUEST",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, with(open, "playerRef", null)));
        golden.http(
                "open: no tenant",
                400,
                "SCOPE_REQUIRED",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, with(open, "tenantId", null)));
        golden.http(
                "open: unsupported currency",
                400,
                "UNSUPPORTED_CURRENCY",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, with(open, "currency", "EUR")));
        golden.http(
                "open: malformed JSON", 400, "INVALID_REQUEST", kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, "{"));
        golden.http(
                "open: unknown field",
                400,
                "INVALID_REQUEST",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, with(open, "extra", "x")));
        golden.http("open: no token", 401, "UNAUTHENTICATED", kernel.post(wallet(), null, WALLETS, open));
        golden.http("open: unknown token", 401, "UNAUTHENTICATED", kernel.post(wallet(), "no", WALLETS, open));
        golden.http("open: wrong permission", 403, "FORBIDDEN", kernel.post(wallet(), TRANSACTIONS, WALLETS, open));
        golden.http(
                "open: scope not granted",
                403,
                "FORBIDDEN",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, with(open, "tenantId", UUID.randomUUID())));

        // Funds, so that every read has content.
        UUID fundedOperation = succeeded(kernel.deposit(id, "100.00", key())).id("operationId");
        golden.http("get: found", 200, null, walletGet(TRANSACTIONS, "/" + id + scope()));
        golden.http("get: unknown", 404, "NOT_FOUND", walletGet(TRANSACTIONS, "/" + UUID.randomUUID() + scope()));
        golden.http("get: wrong permission", 403, "FORBIDDEN", walletGet(PLAYER_ACCOUNT, "/" + id + scope()));
        golden.http("get: malformed id", 400, "INVALID_REQUEST", walletGet(TRANSACTIONS, "/not-a-uuid" + scope()));
        golden.http("get: no scope", 400, "INVALID_REQUEST", walletGet(TRANSACTIONS, "/" + id));
        golden.http("get: no token", 401, "UNAUTHENTICATED", walletGet(null, "/" + id + scope()));

        // Effects of the owner API.
        UUID holdId = UUID.randomUUID();
        Map<String, Object> placed = hold(holdId, "10.00");
        golden.http("hold: applied", 200, null, walletPost("/" + id + "/holds", placed));
        golden.http("hold: replayed", 200, null, walletPost("/" + id + "/holds", placed));
        golden.http(
                "hold: same key, other payload",
                409,
                "IDEMPOTENCY_CONFLICT",
                walletPost("/" + id + "/holds", with(placed, "amount", "11.00")));
        golden.http(
                "hold: same operation, other intent",
                409,
                "OPERATION_CONFLICT",
                walletPost("/" + id + "/holds", with(placed, "intentHash", "6".repeat(64))));
        golden.http(
                "hold: denied for funds",
                200,
                null,
                walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "1000.00")));
        golden.http("hold: identifier used", 409, "HOLD_EXISTS", walletPost("/" + id + "/holds", hold(holdId, "1.00")));
        golden.http(
                "hold: not positive",
                400,
                "INVALID_AMOUNT",
                walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "0.00")));
        golden.http(
                "hold: not decimal",
                400,
                "INVALID_AMOUNT",
                walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "1e2")));
        golden.http(
                "hold: scale", 400, "INVALID_SCALE", walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "1.001")));
        golden.http(
                "hold: range",
                400,
                "AMOUNT_OUT_OF_RANGE",
                walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "999999999999999999.00")));
        golden.http(
                "hold: number as amount",
                400,
                "INVALID_REQUEST",
                walletPost("/" + id + "/holds", with(hold(UUID.randomUUID(), "1.00"), "amount", 1)));
        golden.http(
                "hold: currency",
                400,
                "UNSUPPORTED_CURRENCY",
                walletPost("/" + id + "/holds", with(hold(UUID.randomUUID(), "1.00"), "currency", "EUR")));
        golden.http(
                "hold: command key",
                400,
                "INVALID_COMMAND_KEY",
                walletPost("/" + id + "/holds", with(hold(UUID.randomUUID(), "1.00"), "commandKey", "bad key")));
        golden.http(
                "hold: intent fingerprint",
                400,
                "INVALID_REQUEST",
                walletPost("/" + id + "/holds", with(hold(UUID.randomUUID(), "1.00"), "intentHash", "x")));
        golden.http(
                "hold: no operation",
                400,
                "INVALID_REQUEST",
                walletPost("/" + id + "/holds", with(hold(UUID.randomUUID(), "1.00"), "operationId", null)));
        golden.http(
                "hold: unknown mode",
                400,
                "INVALID_REQUEST",
                kernel.post(
                        wallet(),
                        TRANSACTIONS,
                        WALLETS + "/" + id + "/holds",
                        hold(UUID.randomUUID(), "1.00"),
                        modeHeader("OTHER")));
        golden.http(
                "hold: unknown wallet",
                404,
                "NOT_FOUND",
                walletPost("/" + UUID.randomUUID() + "/holds", hold(UUID.randomUUID(), "1.00")));
        golden.http(
                "hold: wrong permission",
                403,
                "FORBIDDEN",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS + "/" + id + "/holds", hold(UUID.randomUUID(), "1.00")));
        golden.http(
                "hold: no epoch",
                400,
                "RECOVERY_EPOCH_REQUIRED",
                kernel.post(
                        wallet(),
                        TRANSACTIONS,
                        WALLETS + "/" + id + "/holds",
                        hold(UUID.randomUUID(), "1.00"),
                        Map.of()));
        golden.http(
                "hold: other epoch",
                503,
                "RECOVERY_EPOCH_MISMATCH",
                kernel.post(
                        wallet(),
                        TRANSACTIONS,
                        WALLETS + "/" + id + "/holds",
                        hold(UUID.randomUUID(), "1.00"),
                        epochHeader(control.epoch() + 1)));
        Databases.Lock locked =
                Databases.lock("wallet", "SELECT 1 FROM wallet_account WHERE id = '" + id + "' FOR UPDATE");
        try {
            golden.http(
                    "hold: wallet locked elsewhere",
                    500,
                    "UNKNOWN",
                    walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "1.00")));
        } finally {
            locked.close();
        }

        String holdPath = "/" + id + "/holds/" + holdId;
        Map<String, Object> bound = decision();
        golden.http("binding: applied", 200, null, walletPost(holdPath + "/binding", bound));
        golden.http("binding: denied", 200, null, walletPost(holdPath + "/binding", decision()));
        golden.http(
                "binding: unknown hold",
                404,
                "NOT_FOUND",
                walletPost("/" + id + "/holds/" + UUID.randomUUID() + "/binding", decision()));
        golden.http("release: decided elsewhere", 409, "HOLD_DECIDED", walletPost(holdPath + "/release", decision()));
        Object decider = bound.get("operationId");
        golden.http(
                "capture: amounts do not add up",
                409,
                "HOLD_AMOUNT_MISMATCH",
                walletPost(holdPath + "/capture", with(capture("1.00", "1.00", "0.00"), "operationId", decider)));
        golden.http(
                "capture: negative",
                400,
                "INVALID_AMOUNT",
                walletPost(holdPath + "/capture", with(capture("11.00", "-1.00", "0.00"), "operationId", decider)));
        golden.http(
                "capture: applied",
                200,
                null,
                walletPost(holdPath + "/capture", with(capture("10.00", "0.00", "4.00"), "operationId", decider)));
        golden.http(
                "capture: already ended",
                409,
                "HOLD_TERMINAL",
                walletPost(holdPath + "/capture", with(capture("10.00", "0.00", "0.00"), "operationId", decider)));
        UUID released = UUID.randomUUID();
        walletPost("/" + id + "/holds", hold(released, "3.00"));
        golden.http(
                "release: applied", 200, null, walletPost("/" + id + "/holds/" + released + "/release", decision()));
        golden.http(
                "release: already ended",
                409,
                "HOLD_TERMINAL",
                walletPost("/" + id + "/holds/" + released + "/release", decision()));
        golden.http(
                "release: unknown hold",
                404,
                "NOT_FOUND",
                walletPost("/" + id + "/holds/" + UUID.randomUUID() + "/release", decision()));

        Map<String, Object> credited = credit("5.00");
        golden.http("credit: applied", 200, null, walletPost("/" + id + "/credits", credited));
        golden.http(
                "credit: journal applied twice",
                409,
                "DUPLICATE_EFFECT",
                walletPost("/" + id + "/credits", with(credit("5.00"), "journalId", credited.get("journalId"))));
        golden.http("credit: not positive", 400, "INVALID_AMOUNT", walletPost("/" + id + "/credits", credit("0.00")));
        golden.http(
                "credit: unknown wallet",
                404,
                "NOT_FOUND",
                walletPost("/" + UUID.randomUUID() + "/credits", credit("1.00")));

        // Reads of the audit credential.
        golden.http("list: all", 200, null, walletGet(RECONCILIATION_WALLET, scope()), "walletIds");
        golden.http("list: limit", 400, "INVALID_REQUEST", walletGet(RECONCILIATION_WALLET, scope() + "&limit=501"));
        golden.http("list: wrong permission", 403, "FORBIDDEN", walletGet(TRANSACTIONS, scope()));
        golden.http(
                "audit: complete",
                200,
                null,
                walletGet(RECONCILIATION_WALLET, "/" + id + "/audit" + scope()),
                "movements");
        Response page = walletGet(RECONCILIATION_WALLET, "/" + id + "/audit" + scope() + "&limit=1000");
        golden.http("audit: with limit", 200, null, page, "movements");
        golden.http(
                "audit: limit",
                400,
                "INVALID_REQUEST",
                walletGet(RECONCILIATION_WALLET, "/" + id + "/audit" + scope() + "&limit=0"));
        golden.http(
                "audit: unknown",
                404,
                "NOT_FOUND",
                walletGet(RECONCILIATION_WALLET, "/" + UUID.randomUUID() + "/audit" + scope()));
        golden.http(
                "audit: wrong permission", 403, "FORBIDDEN", walletGet(TRANSACTIONS, "/" + id + "/audit" + scope()));
        golden.http("holds: all", 200, null, walletGet(RECONCILIATION_WALLET, "/" + id + "/holds" + scope()), "holds");
        golden.http(
                "holds: unknown",
                404,
                "NOT_FOUND",
                walletGet(RECONCILIATION_WALLET, "/" + UUID.randomUUID() + "/holds" + scope()));
        golden.http(
                "holds: wrong permission", 403, "FORBIDDEN", walletGet(TRANSACTIONS, "/" + id + "/holds" + scope()));
        golden.http(
                "recovery evidence: all",
                200,
                null,
                walletGet(RECONCILIATION_WALLET, "/" + id + "/recovery-evidence" + scope()),
                "operations");
        golden.http(
                "recovery evidence: unknown",
                404,
                "NOT_FOUND",
                walletGet(RECONCILIATION_WALLET, "/" + UUID.randomUUID() + "/recovery-evidence" + scope()));
        golden.http(
                "recovery evidence: wrong permission",
                403,
                "FORBIDDEN",
                walletGet(TRANSACTIONS, "/" + id + "/recovery-evidence" + scope()));

        // Receipt of a command key.
        String receipts = "/" + id + "/receipts/";
        String asked = scope() + "&operationId=" + placed.get("operationId") + "&intentHash=" + SYNTHETIC_INTENT;
        golden.http("receipt: match", 200, null, walletGet(TRANSACTIONS, receipts + placed.get("commandKey") + asked));
        golden.http(
                "receipt: mismatch",
                200,
                null,
                walletGet(
                        TRANSACTIONS,
                        receipts + placed.get("commandKey") + scope() + "&operationId=" + fundedOperation
                                + "&intentHash=" + SYNTHETIC_INTENT));
        golden.http("receipt: unknown key", 404, "NOT_FOUND", walletGet(TRANSACTIONS, receipts + key() + asked));
        golden.http(
                "receipt: malformed key",
                400,
                "INVALID_COMMAND_KEY",
                walletGet(TRANSACTIONS, receipts + "bad~key" + asked));
        golden.http(
                "receipt: malformed intent",
                400,
                "INVALID_REQUEST",
                walletGet(
                        TRANSACTIONS,
                        receipts + placed.get("commandKey") + scope() + "&operationId=" + fundedOperation
                                + "&intentHash=x"));
        golden.http(
                "receipt: wrong permission",
                403,
                "FORBIDDEN",
                walletGet(RECONCILIATION_WALLET, receipts + placed.get("commandKey") + asked));

        // Freeze and governed release.
        String freeze = "/" + id + "/freeze";
        golden.http(
                "freeze: no reason",
                400,
                "REASON_REQUIRED",
                kernel.post(wallet(), RECONCILIATION_FREEZE, WALLETS + freeze, body("reason", " ")));
        golden.http(
                "freeze: wrong permission", 403, "FORBIDDEN", walletPost(freeze, body("reason", "synthetic drift")));
        golden.http(
                "freeze: unknown wallet",
                404,
                "NOT_FOUND",
                kernel.post(
                        wallet(),
                        RECONCILIATION_FREEZE,
                        WALLETS + "/" + UUID.randomUUID() + "/freeze",
                        body("reason", "synthetic drift")));
        String unfreeze = "/" + id + "/unfreeze-requests";
        golden.http(
                "unfreeze request: not frozen",
                409,
                "WALLET_NOT_FROZEN",
                kernel.post(wallet(), RELEASE_MAKER, WALLETS + unfreeze, body("reason", "synthetic evidence")));
        golden.http(
                "freeze: applied",
                200,
                null,
                kernel.post(wallet(), RECONCILIATION_FREEZE, WALLETS + freeze, body("reason", "synthetic drift")));
        golden.http(
                "hold: denied while frozen",
                200,
                null,
                walletPost("/" + id + "/holds", hold(UUID.randomUUID(), "1.00")));
        golden.http(
                "unfreeze request: no reason",
                400,
                "REASON_REQUIRED",
                kernel.post(wallet(), RELEASE_MAKER, WALLETS + unfreeze, body()));
        golden.http(
                "unfreeze request: wrong permission",
                403,
                "FORBIDDEN",
                kernel.post(wallet(), RELEASE_CHECKER, WALLETS + unfreeze, body("reason", "synthetic evidence")));
        golden.http(
                "unfreeze request: unknown wallet",
                404,
                "NOT_FOUND",
                kernel.post(
                        wallet(),
                        RELEASE_MAKER,
                        WALLETS + "/" + UUID.randomUUID() + "/unfreeze-requests",
                        body("reason", "synthetic evidence")));
        Response requested =
                kernel.post(wallet(), RELEASE_MAKER, WALLETS + unfreeze, body("reason", "synthetic evidence"));
        golden.http("unfreeze request: created", 200, null, requested);
        golden.http(
                "unfreeze request: again",
                409,
                "RELEASE_ALREADY_REQUESTED",
                kernel.post(wallet(), RELEASE_MAKER, WALLETS + unfreeze, body("reason", "synthetic evidence")));
        String approve = "/" + id + "/unfreeze-approvals";
        golden.http(
                "unfreeze approval: no request id",
                400,
                "INVALID_REQUEST",
                kernel.post(wallet(), RELEASE_CHECKER, WALLETS + approve, body()));
        golden.http(
                "unfreeze approval: unknown request",
                409,
                "RELEASE_REQUEST_NOT_PENDING",
                kernel.post(wallet(), RELEASE_CHECKER, WALLETS + approve, body("requestId", UUID.randomUUID())));
        golden.http(
                "unfreeze approval: wrong permission",
                403,
                "FORBIDDEN",
                kernel.post(wallet(), RELEASE_MAKER, WALLETS + approve, body("requestId", requested.id("requestId"))));
        golden.http(
                "unfreeze approval: applied",
                200,
                null,
                kernel.post(
                        wallet(), RELEASE_CHECKER, WALLETS + approve, body("requestId", requested.id("requestId"))));
        golden.verify();
    }

    // ---- Ledger ----

    @Test
    void ledgerApi() {
        Goldens golden = new Goldens("http/ledger");
        UUID player = UUID.randomUUID();
        Map<String, Object> first = journal(balanced(player, "10.00"));
        Response posted = post(first);
        golden.http("post: created", 200, null, posted);
        golden.http("post: replayed", 200, null, post(first));
        golden.http(
                "post: same key, other payload",
                409,
                "IDEMPOTENCY_CONFLICT",
                post(with(first, "lines", balanced(player, "11.00"))));
        golden.http(
                "post: same operation, other intent",
                409,
                "OPERATION_CONFLICT",
                post(with(first, "intentHash", "6".repeat(64))));
        golden.http(
                "post: operation already journaled", 409, "DUPLICATE_EFFECT", post(with(first, "postingKey", key())));
        golden.http(
                "post: one line",
                400,
                "INVALID_JOURNAL",
                post(journal(balanced(player, "1.00").subList(0, 1))));
        golden.http(
                "post: no side",
                400,
                "INVALID_JOURNAL",
                post(journal(List.of(
                        balanced(player, "1.00").getFirst(), line("PLAYER_CASH_LIABILITY", "x", null, "1.00")))));
        golden.http(
                "post: account reference",
                400,
                "INVALID_JOURNAL",
                post(journal(
                        List.of(balanced(player, "1.00").getFirst(), line("PLAYER_CASH_LIABILITY", "", "C", "1.00")))));
        golden.http(
                "post: unknown account",
                400,
                "INVALID_REQUEST",
                post(journal(List.of(balanced(player, "1.00").getFirst(), line("NOT_AN_ACCOUNT", "", "C", "1.00")))));
        golden.http("post: not positive", 400, "INVALID_AMOUNT", post(journal(balanced(player, "0.00"))));
        golden.http("post: scale", 400, "INVALID_SCALE", post(journal(balanced(player, "1.001"))));
        golden.http(
                "post: unbalanced",
                400,
                "UNBALANCED_JOURNAL",
                post(journal(List.of(
                        balanced(player, "1.00").getFirst(),
                        line("PLAYER_CASH_LIABILITY", player.toString(), "C", "2.00")))));
        Map<String, Object> valid = journal(balanced(player, "1.00"));
        golden.http("post: posting key", 400, "INVALID_COMMAND_KEY", post(with(valid, "postingKey", "bad key")));
        golden.http("post: intent fingerprint", 400, "INVALID_REQUEST", post(with(valid, "intentHash", "x")));
        golden.http("post: no operation", 400, "INVALID_REQUEST", post(with(valid, "operationId", null)));
        golden.http("post: currency", 400, "UNSUPPORTED_CURRENCY", post(with(valid, "currency", "EUR")));
        golden.http("post: no book", 400, "SCOPE_REQUIRED", post(with(valid, "bookId", null)));
        golden.http(
                "post: unknown mode",
                400,
                "INVALID_REQUEST",
                kernel.post(ledger(), TRANSACTIONS, JOURNALS, valid, modeHeader("OTHER")));
        golden.http("post: no token", 401, "UNAUTHENTICATED", kernel.post(ledger(), null, JOURNALS, valid));
        golden.http(
                "post: wrong permission",
                403,
                "FORBIDDEN",
                kernel.post(ledger(), RECONCILIATION_LEDGER, JOURNALS, valid));
        golden.http(
                "post: no epoch",
                400,
                "RECOVERY_EPOCH_REQUIRED",
                kernel.post(ledger(), TRANSACTIONS, JOURNALS, valid, Map.of()));
        golden.http(
                "post: other epoch",
                503,
                "RECOVERY_EPOCH_MISMATCH",
                kernel.post(ledger(), TRANSACTIONS, JOURNALS, valid, epochHeader(control.epoch() + 1)));

        Object journalId = posted.id("journalId");
        Response reversal = reverseJournal(journalId, posting());
        golden.http("reverse: created", 200, null, reversal);
        golden.http("reverse: twice", 409, "DUPLICATE_EFFECT", reverseJournal(journalId, posting()));
        golden.http("reverse: a reversal", 409, "NOT_REVERSIBLE", reverseJournal(reversal.id("journalId"), posting()));
        golden.http("reverse: unknown", 404, "NOT_FOUND", reverseJournal(UUID.randomUUID(), posting()));
        golden.http(
                "reverse: posting key",
                400,
                "INVALID_COMMAND_KEY",
                reverseJournal(journalId, with(posting(), "postingKey", "bad key")));
        golden.http(
                "reverse: no operation",
                400,
                "INVALID_REQUEST",
                reverseJournal(journalId, with(posting(), "operationId", null)));

        String journals = JOURNALS + "/";
        golden.http("get: found", 200, null, kernel.get(ledger(), TRANSACTIONS, journals + journalId + scope()));
        golden.http(
                "get: unknown",
                404,
                "NOT_FOUND",
                kernel.get(ledger(), TRANSACTIONS, journals + UUID.randomUUID() + scope()));
        golden.http(
                "get: no token", 401, "UNAUTHENTICATED", kernel.get(ledger(), null, journals + journalId + scope()));

        String receipts = JOURNALS + "/by-posting-key/";
        String asked = scope() + "&operationId=" + first.get("operationId") + "&intentHash=" + SYNTHETIC_INTENT;
        golden.http(
                "receipt: match",
                200,
                null,
                kernel.get(ledger(), TRANSACTIONS, receipts + first.get("postingKey") + asked));
        golden.http(
                "receipt: mismatch",
                200,
                null,
                kernel.get(
                        ledger(),
                        TRANSACTIONS,
                        receipts + first.get("postingKey") + scope() + "&operationId=" + UUID.randomUUID()
                                + "&intentHash=" + SYNTHETIC_INTENT));
        golden.http(
                "receipt: unknown key", 404, "NOT_FOUND", kernel.get(ledger(), TRANSACTIONS, receipts + key() + asked));
        golden.http(
                "receipt: malformed key",
                400,
                "INVALID_COMMAND_KEY",
                kernel.get(ledger(), TRANSACTIONS, receipts + "bad~key" + asked));
        golden.http(
                "receipt: malformed intent",
                400,
                "INVALID_REQUEST",
                kernel.get(
                        ledger(),
                        TRANSACTIONS,
                        receipts + first.get("postingKey") + scope() + "&operationId=" + UUID.randomUUID()
                                + "&intentHash=x"));
        golden.http(
                "receipt: wrong permission",
                403,
                "FORBIDDEN",
                kernel.get(ledger(), RECONCILIATION_LEDGER, receipts + first.get("postingKey") + asked));

        String position = POSITIONS + "/" + player;
        String currency = scope() + "&currency=" + XTS;
        golden.http("position: of a wallet", 200, null, kernel.get(ledger(), TRANSACTIONS, position + currency));
        golden.http(
                "position: currency",
                400,
                "UNSUPPORTED_CURRENCY",
                kernel.get(ledger(), TRANSACTIONS, position + scope() + "&currency=EUR"));
        golden.http(
                "position: no currency",
                400,
                "INVALID_REQUEST",
                kernel.get(ledger(), TRANSACTIONS, position + scope()));
        golden.http("position: unknown token", 401, "UNAUTHENTICATED", kernel.get(ledger(), "no", position + currency));
        golden.http(
                "references: all", 200, null, kernel.get(ledger(), TRANSACTIONS, POSITIONS + scope()), "references");
        golden.http(
                "references: limit",
                400,
                "INVALID_REQUEST",
                kernel.get(ledger(), TRANSACTIONS, POSITIONS + scope() + "&limit=1001"));
        golden.http(
                "journals: all",
                200,
                null,
                kernel.get(ledger(), TRANSACTIONS, position + "/journals" + currency),
                "journals");
        golden.http(
                "journals: with limit",
                200,
                null,
                kernel.get(ledger(), TRANSACTIONS, position + "/journals" + currency + "&limit=1000"),
                "journals");
        golden.http(
                "journals: limit",
                400,
                "INVALID_REQUEST",
                kernel.get(ledger(), TRANSACTIONS, position + "/journals" + currency + "&limit=0"));
        golden.http(
                "journal facts: all",
                200,
                null,
                kernel.get(ledger(), TRANSACTIONS, position + "/journal-facts" + currency),
                "journals");
        golden.verify();
    }

    // ---- Transactions: money ----

    @Test
    void moneyApi() {
        Goldens golden = new Goldens("http/transactions-money");
        UUID walletId = kernel.openWallet();
        Map<String, Object> deposit = intent(walletId, "1000.00");
        Response deposited = moneyPost(CASHIER, "/deposits", deposit);
        golden.http("deposit: succeeded", 200, null, deposited);
        golden.http("deposit: replayed", 200, null, moneyPost(CASHIER, "/deposits", deposit));
        golden.http(
                "deposit: same key, other payload",
                409,
                "IDEMPOTENCY_CONFLICT",
                moneyPost(CASHIER, "/deposits", with(deposit, "amount", "1.00")));
        golden.http(
                "deposit: malformed key",
                400,
                "INVALID_IDEMPOTENCY_KEY",
                moneyPost(CASHIER, "/deposits", with(intent(walletId, "1.00"), "idempotencyKey", "short")));
        golden.http(
                "deposit: reserved key",
                400,
                "INVALID_IDEMPOTENCY_KEY",
                moneyPost(
                        CASHIER,
                        "/deposits",
                        with(intent(walletId, "1.00"), "idempotencyKey", "reservation-expiry:x")));
        golden.http(
                "deposit: no wallet",
                400,
                "INVALID_REQUEST",
                moneyPost(CASHIER, "/deposits", with(intent(walletId, "1.00"), "walletId", null)));
        golden.http("deposit: scale", 400, "INVALID_SCALE", moneyPost(CASHIER, "/deposits", intent(walletId, "1.001")));
        golden.http(
                "deposit: not positive",
                400,
                "INVALID_AMOUNT",
                moneyPost(CASHIER, "/deposits", intent(walletId, "0.00")));
        golden.http(
                "deposit: above the bound",
                400,
                "AMOUNT_ABOVE_MAXIMUM",
                moneyPost(CASHIER, "/deposits", intent(walletId, "10000.01")));
        golden.http(
                "deposit: currency",
                400,
                "UNSUPPORTED_CURRENCY",
                moneyPost(CASHIER, "/deposits", with(intent(walletId, "1.00"), "currency", "EUR")));
        golden.http(
                "deposit: no tenant",
                400,
                "SCOPE_REQUIRED",
                moneyPost(CASHIER, "/deposits", with(intent(walletId, "1.00"), "tenantId", null)));
        golden.http(
                "deposit: wrong permission",
                403,
                "FORBIDDEN",
                moneyPost(CASINO, "/deposits", intent(walletId, "1.00")));
        golden.http(
                "deposit: scope not granted",
                403,
                "FORBIDDEN",
                moneyPost(OTHER_TENANT_CASINO, "/deposits", intent(walletId, "1.00")));
        golden.http(
                "deposit: no token", 401, "UNAUTHENTICATED", moneyPost(null, "/deposits", intent(walletId, "1.00")));
        UUID excluded = kernel.openWallet();
        SyntheticGuard.EXCLUDED_WALLETS.add(excluded);
        Map<String, Object> refused = intent(excluded, "1.00");
        golden.http("deposit: refused by the guard", 403, "DENIED", moneyPost(CASHIER, "/deposits", refused));
        golden.http("deposit: refusal replayed", 403, "DENIED", moneyPost(CASHIER, "/deposits", refused));
        UUID silent = kernel.openWallet();
        SyntheticGuard.UNAVAILABLE_WALLETS.add(silent);
        golden.http(
                "deposit: guard gives no answer",
                503,
                "GUARD_UNAVAILABLE",
                moneyPost(CASHIER, "/deposits", intent(silent, "1.00")));

        Map<String, Object> stake = reservation(walletId, "CASINO", "10.00");
        Response reserved = moneyPost(CASINO, "/reservations", stake);
        golden.http("reserve: succeeded", 200, null, reserved);
        golden.http(
                "reserve: rejected for funds",
                200,
                null,
                moneyPost(CASINO, "/reservations", reservation(walletId, "CASINO", "9000.00")));
        golden.http(
                "reserve: no product",
                400,
                "INVALID_REQUEST",
                moneyPost(CASINO, "/reservations", intent(walletId, "1.00")));
        golden.http(
                "reserve: product not granted",
                403,
                "FORBIDDEN",
                moneyPost(CASINO, "/reservations", reservation(walletId, "CASHIER_WITHDRAWAL", "1.00")));

        String won = "/reservations/" + reserved.id("reservationId");
        Map<String, Object> gross = body("idempotencyKey", key(), "grossReturn", "25.00", "currency", XTS);
        golden.http(
                "loss: partial",
                400,
                "PARTIAL_LOSS_DISABLED",
                moneyPost(CASINO, won + "/loss", body("idempotencyKey", key(), "lossAmount", "1.00", "currency", XTS)));
        golden.http(
                "payout: product",
                400,
                "PRODUCT_NOT_ALLOWED",
                moneyPost(CASINO, won + "/payout-confirmation", body("idempotencyKey", key())));
        golden.http(
                "win: above the bound",
                400,
                "AMOUNT_ABOVE_MAXIMUM",
                moneyPost(CASINO, won + "/win", with(gross, "grossReturn", "10000.01")));
        golden.http(
                "win: unknown reservation",
                404,
                "NOT_FOUND",
                moneyPost(CASINO, "/reservations/" + UUID.randomUUID() + "/win", gross));
        Response win = moneyPost(REVERSER, won + "/win", gross);
        golden.http("win: not the owner of the stake", 404, "NOT_FOUND", win);
        Response settled = moneyPost(CASINO, won + "/win", gross);
        golden.http("win: succeeded", 200, null, settled);
        golden.http(
                "cancel: already settled",
                409,
                "RESERVATION_STATE",
                moneyPost(CASINO, won + "/cancellation", body("idempotencyKey", key())));

        UUID lost = kernel.reserved(walletId, "7.00");
        golden.http(
                "loss: succeeded",
                200,
                null,
                moneyPost(
                        CASINO,
                        "/reservations/" + lost + "/loss",
                        body("idempotencyKey", key(), "lossAmount", "7.00", "currency", XTS)));
        UUID cancelled = kernel.reserved(walletId, "5.00");
        golden.http(
                "cancel: succeeded",
                200,
                null,
                moneyPost(CASINO, "/reservations/" + cancelled + "/cancellation", body("idempotencyKey", key())));
        UUID withdrawal = succeeded(kernel.reserve(CASHIER, walletId, "CASHIER_WITHDRAWAL", "3.00", key()))
                .id("reservationId");
        golden.http(
                "payout: succeeded",
                200,
                null,
                moneyPost(
                        CASHIER,
                        "/reservations/" + withdrawal + "/payout-confirmation",
                        body("idempotencyKey", key())));

        UUID reversible = succeeded(kernel.reserve(REVERSER, walletId, "CASINO", "20.00", key()))
                .id("reservationId");
        UUID settlement =
                succeeded(kernel.win(REVERSER, reversible, "30.00", key())).id("operationId");
        String reverse = "/operations/" + settlement + "/reversal";
        Map<String, Object> reason = body("idempotencyKey", key(), "reason", "synthetic correction");
        golden.http(
                "reversal: no reason",
                400,
                "REASON_REQUIRED",
                moneyPost(REVERSER, reverse, with(reason, "reason", null)));
        golden.http("reversal: wrong permission", 403, "FORBIDDEN", moneyPost(CASINO, reverse, reason));
        golden.http(
                "reversal: unknown",
                404,
                "NOT_FOUND",
                moneyPost(REVERSER, "/operations/" + UUID.randomUUID() + "/reversal", reason));
        Response reversal = moneyPost(REVERSER, reverse, reason);
        golden.http("reversal: succeeded", 200, null, reversal);
        golden.http(
                "reversal: of a reversal",
                409,
                "NOT_REVERSIBLE",
                moneyPost(
                        REVERSER,
                        "/operations/" + reversal.id("operationId") + "/reversal",
                        with(reason, "idempotencyKey", key())));

        String operations = MONEY + "/operations/";
        golden.http(
                "operation: found",
                200,
                null,
                kernel.get(money(), CASHIER, operations + deposited.id("operationId") + scope()));
        golden.http(
                "operation: of another caller",
                404,
                "NOT_FOUND",
                kernel.get(money(), CASINO, operations + deposited.id("operationId") + scope()));
        golden.http(
                "operation: wrong permission",
                403,
                "FORBIDDEN",
                kernel.get(money(), RECONCILIATION_TRANSACTIONS, operations + UUID.randomUUID() + scope()));

        // Unknown outcomes. A lock that is not granted in time is answered 500 UNKNOWN today, not 503 UNAVAILABLE.
        UUID locked = kernel.reserved(walletId, "2.00");
        Databases.Lock lock = Databases.lock(
                "transactions", "SELECT 1 FROM reservation WHERE reservation_id = '" + locked + "' FOR UPDATE");
        try {
            golden.http(
                    "cancel: reservation locked elsewhere",
                    500,
                    "UNKNOWN",
                    moneyPost(CASINO, "/reservations/" + locked + "/cancellation", body("idempotencyKey", key())));
        } finally {
            lock.close();
        }
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/holds");
        Response unknown = moneyPost(CASINO, "/reservations", reservation(walletId, "CASINO", "1.00"));
        golden.http("reserve: pending", 202, null, unknown);
        golden.http(
                "cancel: reservation pending",
                409,
                "RESERVATION_PENDING",
                moneyPost(
                        CASINO,
                        "/reservations/" + unknown.id("reservationId") + "/cancellation",
                        body("idempotencyKey", key())));
        kernel.walletLink.heal();
        kernel.awaitStatus(CASINO, unknown.id("operationId"), "SUCCEEDED");

        // The artifact as it is shipped refuses every new intent.
        kernel.transactions.close();
        kernel.startTransactionsAsShipped();
        golden.http(
                "deposit: as shipped",
                503,
                "GUARD_UNAVAILABLE",
                moneyPost(CASHIER, "/deposits", intent(walletId, "1.00")));
        golden.verify();
    }

    // ---- Transactions: resolution of blocked operations, and the reads of reconciliation ----

    @Test
    void recoveryAndInFlight() {
        Goldens golden = new Goldens("http/transactions-recovery");
        UUID walletId = kernel.fundedWallet("100.00");
        UUID done = succeeded(kernel.deposit(walletId, "1.00", key())).id("operationId");
        kernel.walletLink.inject(Mode.CONFLICT, "/credits");
        Response blocked = kernel.deposit(walletId, "25.00", key());
        golden.http("deposit: blocked", 202, null, blocked);
        UUID operation = blocked.id("operationId");

        String recovery = MONEY + "/recovery/operations";
        golden.http("unfinished: listed", 200, null, kernel.get(money(), RECOVERY_MAKER, recovery + scope()));
        golden.http(
                "unfinished: limit",
                400,
                "INVALID_REQUEST",
                kernel.get(money(), RECOVERY_MAKER, recovery + scope() + "&limit=501"));
        golden.http(
                "unfinished: wrong permission",
                403,
                "FORBIDDEN",
                kernel.get(money(), RECOVERY_CHECKER, recovery + scope()));

        String reads = MONEY + "/reconciliation/wallets";
        golden.http(
                "in flight: wallets",
                200,
                null,
                kernel.get(money(), RECONCILIATION_TRANSACTIONS, reads + scope()),
                "walletIds");
        golden.http(
                "in flight: limit",
                400,
                "INVALID_REQUEST",
                kernel.get(money(), RECONCILIATION_TRANSACTIONS, reads + scope() + "&limit=0"));
        golden.http("in flight: wrong permission", 403, "FORBIDDEN", kernel.get(money(), CASHIER, reads + scope()));
        golden.http(
                "in flight: pending",
                200,
                null,
                kernel.get(money(), RECONCILIATION_TRANSACTIONS, reads + "/" + walletId + "/pending" + scope()));
        UUID stake = kernel.reserved(walletId, "4.00");
        UUID won = succeeded(kernel.reserve(REVERSER, walletId, "CASINO", "6.00", key()))
                .id("reservationId");
        UUID settlement = succeeded(kernel.win(REVERSER, won, "9.00", key())).id("operationId");
        succeeded(kernel.reverse(REVERSER, settlement, key()));
        assertThat(stake).isNotNull();
        golden.http(
                "in flight: obligations",
                200,
                null,
                kernel.get(money(), RECONCILIATION_TRANSACTIONS, reads + "/" + walletId + "/obligations" + scope()),
                "reservations",
                "reversalOperationIds");
        golden.http(
                "in flight: recorded operations",
                200,
                null,
                kernel.get(money(), RECONCILIATION_TRANSACTIONS, reads + "/" + walletId + "/operations" + scope()),
                "operations");

        String requests = recovery + "/" + operation + "/resume-requests";
        String approvals = recovery + "/" + operation + "/resume-approvals";
        golden.http(
                "resume request: no reason",
                400,
                "REASON_REQUIRED",
                kernel.post(money(), RECOVERY_MAKER, requests, body()));
        golden.http(
                "resume request: wrong permission",
                403,
                "FORBIDDEN",
                kernel.post(money(), RECOVERY_CHECKER, requests, body("reason", "synthetic")));
        golden.http(
                "resume request: unknown",
                404,
                "NOT_FOUND",
                kernel.post(
                        money(),
                        RECOVERY_MAKER,
                        recovery + "/" + UUID.randomUUID() + "/resume-requests",
                        body("reason", "synthetic")));
        golden.http(
                "resume request: already finished",
                404,
                "NOT_FOUND",
                kernel.post(
                        money(),
                        RECOVERY_MAKER,
                        recovery + "/" + done + "/resume-requests",
                        body("reason", "synthetic")));
        Response requested = kernel.post(money(), RECOVERY_MAKER, requests, body("reason", "synthetic"));
        golden.http("resume request: created", 200, null, requested);
        golden.http(
                "resume request: again",
                409,
                "RESUME_ALREADY_REQUESTED",
                kernel.post(money(), RECOVERY_MAKER, requests, body("reason", "synthetic")));
        golden.http("unfinished: with a request", 200, null, kernel.get(money(), RECOVERY_MAKER, recovery + scope()));
        golden.http(
                "resume approval: no request id",
                400,
                "INVALID_REQUEST",
                kernel.post(money(), RECOVERY_CHECKER, approvals, body()));
        golden.http(
                "resume approval: unknown request",
                409,
                "RESUME_REQUEST_NOT_PENDING",
                kernel.post(money(), RECOVERY_CHECKER, approvals, body("requestId", UUID.randomUUID())));
        golden.http(
                "resume approval: wrong permission",
                403,
                "FORBIDDEN",
                kernel.post(money(), RECOVERY_MAKER, approvals, body("requestId", requested.id("requestId"))));
        kernel.walletLink.heal();
        golden.http(
                "resume approval: applied",
                200,
                null,
                kernel.post(money(), RECOVERY_CHECKER, approvals, body("requestId", requested.id("requestId"))));
        kernel.awaitStatus(CASHIER, operation, "SUCCEEDED");
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/holds");
        UUID advancing = pending(kernel.reserve(CASINO, walletId, "CASINO", "1.00", key()))
                .id("operationId");
        golden.http(
                "resume request: not blocked",
                409,
                "NOT_BLOCKED",
                kernel.post(
                        money(),
                        RECOVERY_MAKER,
                        recovery + "/" + advancing + "/resume-requests",
                        body("reason", "synthetic")));
        kernel.walletLink.heal();
        kernel.awaitStatus(CASINO, advancing, "SUCCEEDED");
        golden.verify();
    }

    // ---- Transactions and owners during a declared restore ----

    private Response restore(String token, String path, Object body) {
        return kernel.post(money(), token, MONEY + "/restore" + path, body);
    }

    private Response quarantineStatus(String token, String findingId, String scope) {
        return kernel.get(money(), token, MONEY + "/restore/quarantines/" + findingId + scope);
    }

    private Map<String, Object> finding(String id, String category, Object subject, Object operation, String hash) {
        return Map.of(
                "findingId",
                id,
                "category",
                category,
                "subject",
                subject,
                "expectedOperation",
                operation,
                "intentHash",
                hash);
    }

    @Test
    void restore() {
        Goldens golden = new Goldens("http/transactions-restore");
        RestoreScenario scenario = new RestoreScenario(kernel);
        UUID walletId = kernel.fundedWallet("100.00");
        UUID done = succeeded(kernel.deposit(walletId, "1.00", key())).id("operationId");
        String doneHash =
                Databases.value("transactions", "SELECT payload_hash FROM money_operation WHERE id = ?", done);
        UUID stake = kernel.reserved(walletId, "10.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        pending(kernel.deposit(walletId, "25.00", key()));

        golden.http(
                "reassert: while open",
                503,
                "RECOVERY_IN_PROGRESS",
                restore(RESTORE_OPERATOR, "/reassertions", body("incidentId", control.incidentId())));
        golden.http(
                "quarantine: while open",
                503,
                "RECOVERY_IN_PROGRESS",
                restore(
                        RESTORE_OPERATOR,
                        "/quarantine",
                        body(
                                "incidentId",
                                control.incidentId(),
                                "findings",
                                List.of(finding("f-open", "OPERATION", done, done, doneHash)))));

        scenario.incident();
        kernel.walletLink.heal();
        golden.http(
                "money: deposit during an incident",
                503,
                "RECOVERY_IN_PROGRESS",
                moneyPost(CASHIER, "/deposits", intent(walletId, "1.00")));
        golden.http(
                "money: cancel during an incident",
                503,
                "RECOVERY_IN_PROGRESS",
                moneyPost(CASINO, "/reservations/" + stake + "/cancellation", body("idempotencyKey", key())));
        golden.http(
                "wallet: hold during an incident",
                503,
                "RECOVERY_IN_PROGRESS",
                walletPost("/" + walletId + "/holds", hold(UUID.randomUUID(), "1.00")));
        golden.http(
                "ledger: post during an incident",
                503,
                "RECOVERY_IN_PROGRESS",
                post(journal(balanced(UUID.randomUUID(), "1.00"))));

        scenario.reasserting();
        golden.http(
                "wallet: reasserted effect denied",
                503,
                "REASSERT_DEFERRED",
                kernel.post(
                        wallet(),
                        TRANSACTIONS,
                        WALLETS + "/" + walletId + "/holds",
                        hold(UUID.randomUUID(), "100000.00"),
                        modeHeader("REASSERT")));
        golden.http(
                "reassert: no incident", 400, "INVALID_REQUEST", restore(RESTORE_OPERATOR, "/reassertions", body()));
        golden.http(
                "reassert: half a scope",
                400,
                "INVALID_REQUEST",
                restore(
                        RESTORE_OPERATOR,
                        "/reassertions",
                        with(body("incidentId", scenario.incident), "bookId", null)));
        golden.http(
                "reassert: every scope without the permission",
                403,
                "FORBIDDEN",
                restore(RESTORE_OPERATOR, "/reassertions", Map.of("incidentId", scenario.incident)));
        golden.http(
                "reassert: another incident",
                409,
                "INCIDENT_MISMATCH",
                restore(RESTORE_ALL_OPERATOR, "/reassertions", body("incidentId", UUID.randomUUID())));
        golden.http(
                "reassert: wrong permission",
                403,
                "FORBIDDEN",
                restore(CASHIER, "/reassertions", body("incidentId", scenario.incident)));
        golden.http(
                "reassert: report",
                200,
                null,
                restore(RESTORE_OPERATOR, "/reassertions", body("incidentId", scenario.incident)));

        scenario.reconciling();
        UUID lostReservation = stake;
        List<Map<String, Object>> operationFinding =
                List.of(finding("finding-operation", "OPERATION", done, done, doneHash));
        Map<String, Object> quarantine = body("incidentId", scenario.incident, "findings", operationFinding);
        golden.http(
                "quarantine: no incident",
                400,
                "INVALID_REQUEST",
                restore(RESTORE_OPERATOR, "/quarantine", with(quarantine, "incidentId", null)));
        golden.http(
                "quarantine: no book",
                400,
                "INVALID_REQUEST",
                restore(RESTORE_OPERATOR, "/quarantine", with(quarantine, "bookId", null)));
        golden.http(
                "quarantine: ill stated",
                400,
                "INVALID_REQUEST",
                restore(
                        RESTORE_OPERATOR,
                        "/quarantine",
                        with(quarantine, "findings", List.of(finding("bad id", "OPERATION", done, done, doneHash)))));
        golden.http(
                "quarantine: unknown category",
                400,
                "INVALID_REQUEST",
                restore(
                        RESTORE_OPERATOR,
                        "/quarantine",
                        with(quarantine, "findings", List.of(finding("f", "OTHER", done, done, doneHash)))));
        golden.http(
                "quarantine: another incident",
                409,
                "INCIDENT_MISMATCH",
                restore(RESTORE_OPERATOR, "/quarantine", with(quarantine, "incidentId", UUID.randomUUID())));
        golden.http(
                "quarantine: wrong permission", 403, "FORBIDDEN", restore(LIFT_OPERATOR, "/quarantine", quarantine));
        control.answerEvidenceWith(409);
        golden.http(
                "quarantine: control plane refuses",
                409,
                "QUARANTINE_NOT_KEPT",
                restore(RESTORE_OPERATOR, "/quarantine", quarantine));
        control.answerEvidenceWith(500);
        golden.http(
                "quarantine: control plane fails",
                503,
                "QUARANTINE_NOT_KEPT",
                restore(RESTORE_OPERATOR, "/quarantine", quarantine));
        control.answerEvidenceWith(200);
        golden.http("quarantine: applied", 200, null, restore(RESTORE_OPERATOR, "/quarantine", quarantine));
        golden.http("quarantine: again", 200, null, restore(RESTORE_OPERATOR, "/quarantine", quarantine));
        golden.http(
                "quarantine: finding stated otherwise",
                409,
                "QUARANTINE_CONFLICT",
                restore(
                        RESTORE_OPERATOR,
                        "/quarantine",
                        with(
                                quarantine,
                                "findings",
                                List.of(finding("finding-operation", "OPERATION", done, done, "7".repeat(64))))));
        UUID decider = UUID.randomUUID();
        golden.http(
                "quarantine: a reservation",
                200,
                null,
                restore(
                        RESTORE_OPERATOR,
                        "/quarantine",
                        with(
                                quarantine,
                                "findings",
                                List.of(finding(
                                        "finding-reservation",
                                        "RESERVATION",
                                        lostReservation,
                                        decider,
                                        SYNTHETIC_INTENT)))));

        golden.http("status: active", 200, null, quarantineStatus(RECOVERY_MAKER, "finding-operation", scope()));
        golden.http(
                "status: unknown finding",
                404,
                "NOT_FOUND",
                quarantineStatus(RECOVERY_MAKER, "finding-unknown", scope()));
        golden.http(
                "status: of another scope",
                404,
                "NOT_FOUND",
                quarantineStatus(
                        LIFT_READER_OTHER,
                        "finding-operation",
                        "?tenantId=" + kernel.otherTenant + "&bookId=" + kernel.otherBook));
        golden.http(
                "status: scope not granted",
                403,
                "FORBIDDEN",
                quarantineStatus(LIFT_READER_OTHER, "finding-operation", scope()));
        golden.http(
                "status: malformed finding",
                400,
                "INVALID_REQUEST",
                quarantineStatus(RECOVERY_MAKER, "bad~id", scope()));
        golden.http(
                "status: wrong permission",
                403,
                "FORBIDDEN",
                quarantineStatus(RESTORE_OPERATOR, "finding-operation", scope()));

        String lift = "/incidents/" + scenario.incident + "/quarantines/finding-operation/lift";
        golden.http("lift: no proof", 400, "INVALID_REQUEST", restore(LIFT_OPERATOR, lift, body()));
        golden.http(
                "lift: empty proof",
                403,
                "RECOVERY_AUTHORIZATION_INVALID",
                restore(LIFT_OPERATOR, lift, body("proof", Map.of())));
        golden.http(
                "lift: another incident",
                409,
                "INCIDENT_MISMATCH",
                restore(
                        LIFT_OPERATOR,
                        "/incidents/" + UUID.randomUUID() + "/quarantines/finding-operation/lift",
                        body("proof", Map.of())));
        golden.http(
                "lift: wrong permission", 403, "FORBIDDEN", restore(RESTORE_OPERATOR, lift, body("proof", Map.of())));

        scenario.reopen();
        golden.http(
                "money: another decision about a quarantined reservation",
                409,
                "RESERVATION_UNDER_RECOVERY",
                moneyPost(CASINO, "/reservations/" + stake + "/cancellation", body("idempotencyKey", key())));
        golden.verify();
    }

    // ---- Reconciliation ----

    private Response run(String token, Object body) {
        return kernel.post(reconciliationUri(), token, RUNS, body);
    }

    private Response recoveryRun(Object body) {
        return kernel.post(reconciliationUri(), OPERATIONS, RECOVERY_RUNS, body);
    }

    private Response read(String token, String path) {
        return kernel.get(reconciliationUri(), token, "/v1/reconciliation" + path);
    }

    private static String runStatus(Response response) {
        return response.body().get("status").asString();
    }

    @Test
    void reconciliation() {
        Goldens golden = new Goldens("http/reconciliation");
        Databases.fresh("reconciliation");
        reconciliation = kernel.startReconciliation();
        UUID walletId = kernel.fundedWallet("100.00");
        kernel.reserved(walletId, "10.00");

        Response passed = run(OPERATIONS, body());
        assertThat(runStatus(passed)).isEqualTo("PASSED");
        golden.http("run: passed", 200, null, passed);
        golden.http("run: no tenant", 400, "SCOPE_REQUIRED", run(OPERATIONS, with(body(), "tenantId", null)));
        golden.http(
                "run: scope not granted",
                403,
                "FORBIDDEN",
                run(OPERATIONS, with(body(), "tenantId", UUID.randomUUID())));
        golden.http("run: unknown token", 401, "UNAUTHENTICATED", run("no", body()));
        golden.http("run: malformed", 400, "INVALID_REQUEST", run(OPERATIONS, "{"));
        golden.http("get: found", 200, null, read(OPERATIONS, "/runs/" + passed.id("runId") + scope()));
        golden.http("get: unknown", 404, "NOT_FOUND", read(OPERATIONS, "/runs/" + UUID.randomUUID() + scope()));
        golden.http(
                "get: scope not granted",
                403,
                "FORBIDDEN",
                read(
                        OPERATIONS,
                        "/runs/" + passed.id("runId") + "?tenantId=" + UUID.randomUUID() + "&bookId=" + kernel.book));
        golden.http("discrepancies: none", 200, null, read(OPERATIONS, "/discrepancies" + scope()));
        golden.http(
                "discrepancies: limit",
                400,
                "INVALID_REQUEST",
                read(OPERATIONS, "/discrepancies" + scope() + "&limit=501"));
        golden.http("discrepancies: no token", 401, "UNAUTHENTICATED", read(null, "/discrepancies" + scope()));

        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        Response inconclusive = run(OPERATIONS, body());
        golden.http("run: a wallet could not be read", 200, null, inconclusive);
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/player-cash");
        golden.http("run: a source is down", 200, null, run(OPERATIONS, body()));
        kernel.ledgerLink.heal();

        // A recovery run states its evidence.
        RestoreScenario scenario = new RestoreScenario(kernel);
        scenario.incident();
        scenario.reasserting();
        scenario.reconciling();
        Map<String, Object> recovery = body("incidentId", scenario.incident, "checkpointSequence", 0);
        golden.http(
                "recovery run: no incident", 400, "INVALID_REQUEST", recoveryRun(with(recovery, "incidentId", null)));
        golden.http(
                "recovery run: negative checkpoint",
                400,
                "INVALID_REQUEST",
                recoveryRun(with(recovery, "checkpointSequence", -1)));
        golden.http(
                "recovery run: unknown token",
                401,
                "UNAUTHENTICATED",
                kernel.post(reconciliationUri(), CASHIER, RECOVERY_RUNS, recovery));
        golden.http("recovery run: passed", 200, null, recoveryRun(recovery));
        control.answerEvidenceWith(409);
        golden.http("recovery run: evidence refused", 200, null, recoveryRun(recovery));
        control.answerEvidenceWith(200);
        control.answerTicketsWith(409);
        golden.http("recovery run: no ticket", 200, null, recoveryRun(recovery));
        control.answerTicketsWith(200);
        FaultProxy.Hold hold = kernel.ledgerLink.holdBeforeDelivery("/player-cash");
        CompletableFuture<Response> first = CompletableFuture.supplyAsync(() -> recoveryRun(recovery));
        hold.awaitArrival();
        golden.http("recovery run: another is running", 409, "RECOVERY_RUN_IN_PROGRESS", recoveryRun(recovery));
        hold.release();
        first.join();
        scenario.reopen();

        // A journal that no movement explains freezes the wallet; one that no wallet explains is an orphan.
        List<UUID> accounts = new ArrayList<>(List.of(walletId, UUID.randomUUID()));
        for (UUID account : accounts) {
            assertThat(post(journal(balanced(account, "3.00"))).status()).isEqualTo(200);
        }
        Response drifted = run(OPERATIONS, body());
        assertThat(runStatus(drifted)).isEqualTo("DISCREPANCIES");
        golden.http("run: discrepancies", 200, null, drifted);
        golden.http("discrepancies: listed", 200, null, read(OPERATIONS, "/discrepancies" + scope()), "discrepancies");
        golden.verify();
    }

    // ---- Without a lease from the control plane ----

    @Test
    void withoutARecoveryLease() {
        Goldens golden = new Goldens("http/fence-unavailable");
        reconciliation = kernel.startReconciliation();
        UUID walletId = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(walletId, "10.00");
        UUID journalId = post(journal(balanced(UUID.randomUUID(), "1.00"))).id("journalId");
        control.reachable(false);
        // Longer than the time that the stand-in grants a lease for.
        RestoreScenario.pause(4_500);
        golden.http(
                "wallet: hold",
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                walletPost("/" + walletId + "/holds", hold(UUID.randomUUID(), "1.00")));
        golden.http(
                "wallet: open",
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                kernel.post(wallet(), PLAYER_ACCOUNT, WALLETS, body("playerRef", UUID.randomUUID(), "currency", XTS)));
        golden.http(
                "wallet: freeze",
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                kernel.post(
                        wallet(),
                        RECONCILIATION_FREEZE,
                        WALLETS + "/" + walletId + "/freeze",
                        body("reason", "synthetic drift")));
        golden.http("wallet: reading still answers", 200, null, walletGet(TRANSACTIONS, "/" + walletId + scope()));
        golden.http(
                "ledger: post", 503, "RECOVERY_FENCE_UNAVAILABLE", post(journal(balanced(UUID.randomUUID(), "1.00"))));
        golden.http("ledger: reversal", 503, "RECOVERY_FENCE_UNAVAILABLE", reverseJournal(journalId, posting()));
        golden.http(
                "money: deposit",
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                moneyPost(CASHIER, "/deposits", intent(walletId, "1.00")));
        golden.http(
                "money: cancel",
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                moneyPost(CASINO, "/reservations/" + reservation + "/cancellation", body("idempotencyKey", key())));
        golden.http(
                "money: reassert",
                503,
                "RECOVERY_FENCE_UNAVAILABLE",
                restore(RESTORE_OPERATOR, "/reassertions", body("incidentId", control.incidentId())));
        golden.http("reconciliation: run", 503, "RECOVERY_FENCE_UNAVAILABLE", run(OPERATIONS, body()));
        control.reachable(true);
        golden.verify();
    }
}
