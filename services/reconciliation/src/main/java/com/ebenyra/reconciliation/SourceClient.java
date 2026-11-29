package com.ebenyra.reconciliation;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.CorrelationFilter;
import com.ebenyra.platform.Scope;
import java.net.URI;
import java.net.http.HttpClient;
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
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Reads the canonical owners through their APIs. The only command it can send is a wallet freeze, with its own credential.
 * Any failure or unreadable answer is an exception: missing evidence is never treated as agreement.
 */
@Component
public final class SourceClient {

    private static final int PAGE = 200;
    private static final String SCOPE_QUERY = "?tenantId={tenant}&bookId={book}";

    private final RestClient wallet;
    private final RestClient freezer;
    private final RestClient ledger;
    private final RestClient transactions;

    public static class SourceUnavailableException extends RuntimeException {
        public SourceUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record WalletSnapshot(
            CurrencyUnit currency, Money available, Money held, long version, List<Evaluator.Movement> movements) {

        public WalletSnapshot {
            movements = List.copyOf(movements);
        }
    }

    public SourceClient(SourceProperties properties, RestClient.Builder builder) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        this.wallet = client(builder.clone(), factory, properties.walletUrl(), properties.walletToken());
        this.freezer = client(builder.clone(), factory, properties.walletUrl(), properties.walletFreezeToken());
        this.ledger = client(builder.clone(), factory, properties.ledgerUrl(), properties.ledgerToken());
        this.transactions =
                client(builder.clone(), factory, properties.transactionsUrl(), properties.transactionsToken());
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

    public List<UUID> walletIds(Scope scope) {
        List<UUID> all = new ArrayList<>();
        List<UUID> page = page(scope, null);
        while (!page.isEmpty()) {
            all.addAll(page);
            page = page.size() < PAGE ? List.of() : page(scope, page.getLast());
        }
        return all;
    }

    private List<UUID> page(Scope scope, UUID after) {
        String template = "/internal/v1/wallets" + SCOPE_QUERY + "&limit=" + PAGE;
        JsonNode body = after == null
                ? get(wallet, template, scope.tenantId(), scope.bookId())
                : get(wallet, template + "&after={after}", scope.tenantId(), scope.bookId(), after);
        List<UUID> ids = new ArrayList<>();
        required(body, "walletIds").forEach(node -> ids.add(UUID.fromString(node.asString())));
        return ids;
    }

    public WalletSnapshot wallet(Scope scope, UUID walletId) {
        JsonNode body = get(
                wallet,
                "/internal/v1/wallets/{wallet}/audit" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        CurrencyUnit currency = CurrencyUnit.of(text(body, "currency"));
        List<Evaluator.Movement> movements = new ArrayList<>();
        required(body, "movements")
                .forEach(node -> movements.add(new Evaluator.Movement(
                        text(node, "kind"),
                        Money.parse(text(node, "amount"), currency),
                        UUID.fromString(text(node, "operationId")),
                        UUID.fromString(text(node, "journalId")))));
        return new WalletSnapshot(
                currency,
                Money.parse(text(body, "available"), currency),
                Money.parse(text(body, "held"), currency),
                required(body, "version").asLong(),
                movements);
    }

    public List<Evaluator.Journal> journals(Scope scope, UUID walletId, CurrencyUnit currency) {
        JsonNode body = get(
                ledger,
                "/internal/v1/positions/player-cash/{wallet}/journals" + SCOPE_QUERY + "&currency={currency}",
                walletId,
                scope.tenantId(),
                scope.bookId(),
                currency.code());
        List<Evaluator.Journal> journals = new ArrayList<>();
        required(body, "journals")
                .forEach(node -> journals.add(new Evaluator.Journal(
                        UUID.fromString(text(node, "journalId")),
                        UUID.fromString(text(node, "operationId")),
                        Money.parse(text(node, "debit"), currency),
                        Money.parse(text(node, "credit"), currency))));
        return journals;
    }

    public Set<UUID> pendingOperations(Scope scope, UUID walletId) {
        JsonNode body = get(
                transactions,
                "/v1/money/reconciliation/wallets/{wallet}/pending" + SCOPE_QUERY,
                walletId,
                scope.tenantId(),
                scope.bookId());
        Set<UUID> ids = new HashSet<>();
        required(body, "operationIds").forEach(node -> ids.add(UUID.fromString(node.asString())));
        return ids;
    }

    public void freeze(Scope scope, UUID walletId, String reason) {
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

    private static JsonNode get(RestClient client, String template, Object... variables) {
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
