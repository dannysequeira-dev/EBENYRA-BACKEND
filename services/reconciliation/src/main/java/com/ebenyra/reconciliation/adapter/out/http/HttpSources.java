package com.ebenyra.reconciliation.adapter.out.http;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.RecoverySources;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.JournalFact;
import com.ebenyra.reconciliation.domain.Obligations;
import com.ebenyra.reconciliation.domain.OpenOperations;
import com.ebenyra.reconciliation.domain.PlayerCashAccount;
import com.ebenyra.reconciliation.domain.RecordedOperation;
import com.ebenyra.reconciliation.domain.WalletEvidence;
import com.ebenyra.reconciliation.domain.WalletHolds;
import com.ebenyra.reconciliation.domain.WalletReading;
import com.ebenyra.reconciliation.domain.WalletSnapshot;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Reads the canonical owners through their APIs. The only command it can send is a wallet freeze, with its own credential.
 * Any failure or unreadable answer is an exception: missing evidence is never treated as agreement.
 */
public final class HttpSources
        implements WalletSource, LedgerSource, InFlightOperations, WalletFreeze, RecoverySources {

    private static final String SCOPE_QUERY = "?tenantId={tenant}&bookId={book}";

    private final int pageSize;
    private final RestClient wallet;
    private final RestClient freezer;
    private final RestClient ledger;
    private final RestClient transactions;

    public static class SourceUnavailableException extends RuntimeException {
        public SourceUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The credentials are separate values so that no object that prints them travels further. */
    public HttpSources(
            URI walletUrl,
            String walletToken,
            String walletFreezeToken,
            URI ledgerUrl,
            String ledgerToken,
            URI transactionsUrl,
            String transactionsToken,
            Duration connectTimeout,
            Duration readTimeout,
            int pageSize,
            RestClient.Builder builder,
            TransportPolicy transport) {
        this.pageSize = pageSize;
        transport.requireSecureTarget(walletUrl);
        transport.requireSecureTarget(ledgerUrl);
        transport.requireSecureTarget(transactionsUrl);
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.wallet = client(builder.clone(), factory, walletUrl, walletToken);
        this.freezer = client(builder.clone(), factory, walletUrl, walletFreezeToken);
        this.ledger = client(builder.clone(), factory, ledgerUrl, ledgerToken);
        this.transactions = client(builder.clone(), factory, transactionsUrl, transactionsToken);
    }

    private static RestClient client(
            RestClient.Builder builder, JdkClientHttpRequestFactory factory, URI url, String token) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("Source URL and credential are required");
        }
        return builder.requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    @Override
    public List<UUID> walletIds(Scope scope) {
        List<UUID> all = new ArrayList<>();
        List<UUID> page = page(scope, null);
        while (!page.isEmpty()) {
            all.addAll(page);
            page = page.size() < pageSize ? List.of() : page(scope, page.getLast());
        }
        return all;
    }

    private List<UUID> page(Scope scope, UUID after) {
        String template = "/internal/v1/wallets" + SCOPE_QUERY + "&limit=" + pageSize;
        JsonNode body = after == null
                ? get(wallet, template, scope.tenantId(), scope.bookId())
                : get(wallet, template + "&after={after}", scope.tenantId(), scope.bookId(), after);
        List<UUID> ids = new ArrayList<>();
        required(body, "walletIds").forEach(node -> ids.add(UUID.fromString(node.asString())));
        return ids;
    }

    private JsonNode auditPage(Scope scope, UUID walletId, int limit, UUID after) {
        String template = "/internal/v1/wallets/{wallet}/audit" + SCOPE_QUERY + "&limit=" + limit;
        return after == null
                ? get(wallet, template, walletId, scope.tenantId(), scope.bookId())
                : get(wallet, template + "&after={after}", walletId, scope.tenantId(), scope.bookId(), after);
    }

    @Override
    public WalletReading read(Scope scope, UUID walletId) {
        JsonNode first = auditPage(scope, walletId, pageSize, null);
        CurrencyUnit currency = CurrencyUnit.of(text(first, "currency"));
        long version = required(first, "version").asLong();
        List<Evaluator.Movement> movements = new ArrayList<>();
        JsonNode body = first;
        boolean torn = false;
        while (true) {
            required(body, "movements")
                    .forEach(node -> movements.add(new Evaluator.Movement(
                            text(node, "kind"),
                            Money.parse(text(node, "amount"), currency),
                            UUID.fromString(text(node, "operationId")),
                            UUID.fromString(text(node, "journalId")))));
            UUID next = next(body);
            if (next == null) {
                break;
            }
            body = auditPage(scope, walletId, pageSize, next);
            if (required(body, "version").asLong() != version) {
                torn = true;
                break;
            }
        }
        Money available = Money.parse(text(first, "available"), currency);
        Money held = Money.parse(text(first, "held"), currency);
        return torn
                ? new WalletReading.Torn(currency)
                : new WalletReading.Stable(new WalletSnapshot(currency, available, held, version, movements));
    }

    @Override
    public long version(Scope scope, UUID walletId) {
        return required(auditPage(scope, walletId, 1, null), "version").asLong();
    }

    /**
     * Journals are append-only and a journal created while paging has no movement in the snapshot
     * that is being compared, so missing it is the same as reading just before it was written.
     */
    @Override
    public List<Evaluator.Journal> journals(Scope scope, UUID walletId, CurrencyUnit currency) {
        String template = "/internal/v1/positions/player-cash/{wallet}/journals" + SCOPE_QUERY
                + "&currency={currency}&limit=" + pageSize;
        List<Evaluator.Journal> journals = new ArrayList<>();
        UUID after = null;
        do {
            JsonNode body = after == null
                    ? get(ledger, template, walletId, scope.tenantId(), scope.bookId(), currency.code())
                    : get(
                            ledger,
                            template + "&after={after}",
                            walletId,
                            scope.tenantId(),
                            scope.bookId(),
                            currency.code(),
                            after);
            required(body, "journals")
                    .forEach(node -> journals.add(new Evaluator.Journal(
                            UUID.fromString(text(node, "journalId")),
                            UUID.fromString(text(node, "operationId")),
                            Money.parse(text(node, "debit"), currency),
                            Money.parse(text(node, "credit"), currency))));
            after = next(body);
        } while (after != null);
        return journals;
    }

    @Override
    public List<PlayerCashAccount> accounts(Scope scope) {
        String template = "/internal/v1/positions/player-cash" + SCOPE_QUERY
                + "&afterRef={ref}&afterCurrency={currency}&limit=" + pageSize;
        List<PlayerCashAccount> accounts = new ArrayList<>();
        PlayerCashAccount last = new PlayerCashAccount("", "");
        int received;
        do {
            JsonNode body = get(ledger, template, scope.tenantId(), scope.bookId(), last.accountRef(), last.currency());
            received = 0;
            for (JsonNode node : required(body, "references")) {
                last = new PlayerCashAccount(text(node, "accountRef"), text(node, "currency"));
                accounts.add(last);
                received++;
            }
        } while (received == pageSize);
        return accounts;
    }

    private static UUID next(JsonNode body) {
        JsonNode node = body.get("nextAfter");
        return node == null || node.isNull() ? null : UUID.fromString(node.asString());
    }

    @Override
    public OpenOperations open(Scope scope, UUID walletId) {
        JsonNode body = get(
                transactions,
                "/v1/money/reconciliation/wallets/{wallet}/pending" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        Set<UUID> blocked = identifiers(body, "blockedOperationIds");
        Set<UUID> advancing = identifiers(body, "operationIds");
        advancing.removeAll(blocked);
        return new OpenOperations(advancing, blocked);
    }

    @Override
    public Obligations obligations(Scope scope, UUID walletId, CurrencyUnit currency) {
        JsonNode body = get(
                transactions,
                "/v1/money/reconciliation/wallets/{wallet}/obligations" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        List<Obligations.Reserved> reservations = new ArrayList<>();
        required(body, "reservations")
                .forEach(node -> reservations.add(new Obligations.Reserved(
                        UUID.fromString(text(node, "reservationId")),
                        text(node, "state"),
                        Money.parse(text(node, "amount"), currency))));
        return new Obligations(reservations, identifiers(body, "reversalOperationIds"));
    }

    @Override
    public WalletHolds holds(Scope scope, UUID walletId, CurrencyUnit currency) {
        JsonNode body = get(
                wallet,
                "/internal/v1/wallets/{wallet}/holds" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        List<WalletHolds.Held> holds = new ArrayList<>();
        required(body, "holds")
                .forEach(node -> holds.add(new WalletHolds.Held(
                        UUID.fromString(text(node, "holdId")),
                        Money.parse(text(node, "amount"), currency),
                        text(node, "state"),
                        optionalId(node, "decidedBy"))));
        return new WalletHolds(required(body, "version").asLong(), holds);
    }

    @Override
    public List<UUID> recordedWallets(Scope scope) {
        String template = "/v1/money/reconciliation/wallets" + SCOPE_QUERY + "&limit=" + pageSize;
        List<UUID> all = new ArrayList<>();
        UUID after = null;
        while (true) {
            JsonNode body = after == null
                    ? get(transactions, template, scope.tenantId(), scope.bookId())
                    : get(transactions, template + "&after={after}", scope.tenantId(), scope.bookId(), after);
            List<UUID> page = new ArrayList<>();
            required(body, "walletIds").forEach(node -> page.add(UUID.fromString(node.asString())));
            all.addAll(page);
            if (page.size() < pageSize) {
                return all;
            }
            after = page.getLast();
        }
    }

    @Override
    public List<RecordedOperation> recordedOperations(Scope scope, UUID walletId) {
        JsonNode body = get(
                transactions,
                "/v1/money/reconciliation/wallets/{wallet}/operations" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        List<RecordedOperation> operations = new ArrayList<>();
        required(body, "operations").forEach(node -> {
            Set<String> steps = new HashSet<>();
            required(node, "completedSteps").forEach(step -> steps.add(step.asString()));
            operations.add(new RecordedOperation(
                    UUID.fromString(text(node, "operationId")),
                    text(node, "type"),
                    text(node, "status"),
                    required(node, "blocked").asBoolean(),
                    optionalId(node, "reservationId"),
                    text(node, "payloadHash"),
                    optionalId(node, "journalId"),
                    node.get("identityVersion") == null
                                    || node.get("identityVersion").isNull()
                            ? null
                            : node.get("identityVersion").asInt(),
                    steps));
        });
        return operations;
    }

    @Override
    public WalletEvidence walletEvidence(Scope scope, UUID walletId) {
        JsonNode body = get(
                wallet,
                "/internal/v1/wallets/{wallet}/recovery-evidence" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        List<WalletEvidence.Effects> operations = new ArrayList<>();
        required(body, "operations").forEach(node -> {
            Set<String> effects = new HashSet<>();
            required(node, "effects").forEach(effect -> effects.add(effect.asString()));
            JsonNode hash = node.get("intentHash");
            operations.add(new WalletEvidence.Effects(
                    UUID.fromString(text(node, "operationId")),
                    hash == null || hash.isNull() ? null : hash.asString(),
                    effects));
        });
        return new WalletEvidence(
                required(body, "version").asLong(),
                text(body, "status"),
                required(body, "freezeSequence").asLong(),
                operations);
    }

    @Override
    public List<JournalFact> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency) {
        JsonNode body = get(
                ledger,
                "/internal/v1/positions/player-cash/{wallet}/journal-facts" + SCOPE_QUERY + "&currency={currency}",
                walletId,
                scope.tenantId(),
                scope.bookId(),
                currency.code());
        List<JournalFact> facts = new ArrayList<>();
        required(body, "journals").forEach(node -> {
            JsonNode hash = node.get("intentHash");
            facts.add(new JournalFact(
                    UUID.fromString(text(node, "journalId")),
                    UUID.fromString(text(node, "operationId")),
                    hash == null || hash.isNull() ? null : hash.asString(),
                    optionalId(node, "reservationId"),
                    optionalId(node, "reversalOf")));
        });
        return facts;
    }

    private static UUID optionalId(JsonNode body, String field) {
        JsonNode node = body.get(field);
        return node == null || node.isNull() ? null : UUID.fromString(node.asString());
    }

    private static Set<UUID> identifiers(JsonNode body, String field) {
        Set<UUID> ids = new HashSet<>();
        required(body, field).forEach(node -> ids.add(UUID.fromString(node.asString())));
        return ids;
    }

    @Override
    public void freeze(Scope scope, UUID walletId, String reason) {
        requireNoTransaction();
        try {
            freezer.post()
                    .uri("/internal/v1/wallets/{wallet}/freeze", walletId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("tenantId", scope.tenantId(), "bookId", scope.bookId(), "reason", reason))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw new SourceUnavailableException("The wallet could not be frozen", e);
        }
    }

    /** A remote call must never hold a database transaction open. */
    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A source must not be called inside a database transaction");
        }
    }

    private static JsonNode get(RestClient client, String template, Object... variables) {
        requireNoTransaction();
        try {
            RestClient.RequestHeadersSpec<?> request = client.get().uri(template, variables);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            JsonNode body = request.retrieve().body(JsonNode.class);
            if (body == null) {
                throw new SourceUnavailableException("A source returned no content", null);
            }
            return body;
        } catch (RestClientException e) {
            throw new SourceUnavailableException("A source could not be read", e);
        }
    }

    private static JsonNode required(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            throw new SourceUnavailableException("A source response lacks " + field, null);
        }
        return node;
    }

    private static String text(JsonNode body, String field) {
        return required(body, field).asString();
    }
}
