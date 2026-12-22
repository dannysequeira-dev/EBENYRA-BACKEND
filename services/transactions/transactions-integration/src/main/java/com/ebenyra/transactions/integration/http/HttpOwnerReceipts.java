package com.ebenyra.transactions.integration.http;

import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.service.ports.output.OwnerReceipts;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads, from the owner of a step, what the owner holds for the original command key of the step (ADR-024). It
 * only ever sends a {@code GET}: no effect, no epoch header, no recovery mode. The Wallet answers with the receipt
 * that it stored, the Ledger with the journal that the posting key created, each only for the operation and the
 * intent that are named. It refuses to run inside a database transaction.
 */
public final class HttpOwnerReceipts implements OwnerReceipts {

    private static final String WALLET_RECEIPT =
            "/internal/v1/wallets/{wallet}/receipts/{key}?tenantId={tenant}&bookId={book}"
                    + "&operationId={operation}&intentHash={intent}";
    private static final String LEDGER_RECEIPT =
            "/internal/v1/journals/by-posting-key/{key}?tenantId={tenant}&bookId={book}"
                    + "&operationId={operation}&intentHash={intent}";

    private static final Set<String> CONFLICTS = Set.of("OPERATION_CONFLICT", "IDEMPOTENCY_CONFLICT");

    private final RestClient wallet;
    private final RestClient ledger;
    private final JsonMapper json;

    /** The credentials are separate values so that no object that prints them travels further. */
    public HttpOwnerReceipts(
            URI walletUrl,
            String walletToken,
            URI ledgerUrl,
            String ledgerToken,
            Duration connectTimeout,
            Duration readTimeout,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        transport.requireSecureTarget(walletUrl);
        transport.requireSecureTarget(ledgerUrl);
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.wallet = client(builder.clone(), factory, walletUrl, walletToken);
        this.ledger = client(builder.clone(), factory, ledgerUrl, ledgerToken);
        this.json = json;
    }

    private static RestClient client(
            RestClient.Builder builder, JdkClientHttpRequestFactory factory, URI url, String token) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("Downstream URL and credential are required");
        }
        return builder.requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    @Override
    public OwnerAnswer read(MoneyOperation operation, Step step) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        String key = operation.commandKey(step);
        return switch (step) {
            case LEDGER_POST, LEDGER_REVERSE -> ledgerJournal(operation, key);
            case WALLET_HOLD, WALLET_BIND, WALLET_CAPTURE, WALLET_CREDIT, WALLET_RELEASE ->
                walletReceipt(operation, key);
            case WALLET_VERIFY, DONE ->
                throw new IllegalArgumentException("The step " + step + " has no owner receipt to read");
        };
    }

    private OwnerAnswer walletReceipt(MoneyOperation operation, String key) {
        Reply reply = get(
                wallet,
                WALLET_RECEIPT,
                operation.walletId(),
                key,
                operation.scope().tenantId(),
                operation.scope().bookId(),
                operation.id(),
                operation.payloadHash());
        return answer(reply, "receipt", receipt -> {
            String status = text(receipt, "status");
            if ("APPLIED".equals(status)) {
                return new OwnerAnswer.Confirmed(text(receipt, "movementId"), null);
            }
            if ("DENIED".equals(status)) {
                return new OwnerAnswer.Denied(text(receipt, "reason"));
            }
            return new OwnerAnswer.Unavailable("UNREADABLE_RECEIPT");
        });
    }

    private OwnerAnswer ledgerJournal(MoneyOperation operation, String key) {
        Reply reply = get(
                ledger,
                LEDGER_RECEIPT,
                key,
                operation.scope().tenantId(),
                operation.scope().bookId(),
                operation.id(),
                operation.payloadHash());
        return answer(reply, "journal", journal -> {
            String id = text(journal, "journalId");
            if (id == null) {
                return new OwnerAnswer.Unavailable("UNREADABLE_RECEIPT");
            }
            try {
                return new OwnerAnswer.Confirmed(id, UUID.fromString(id));
            } catch (IllegalArgumentException e) {
                return new OwnerAnswer.Unavailable("UNREADABLE_RECEIPT");
            }
        });
    }

    /** Only the owner's own code proves absence or conflict; any other answer is no answer. */
    private static OwnerAnswer answer(
            Reply reply, String field, java.util.function.Function<JsonNode, OwnerAnswer> match) {
        if (reply.status() == 404 && "NOT_FOUND".equals(text(reply.body(), "code"))) {
            return new OwnerAnswer.NotFound();
        }
        if (reply.status() == 409 && CONFLICTS.contains(text(reply.body(), "code"))) {
            return new OwnerAnswer.Mismatch();
        }
        if (reply.status() != 200 || reply.body() == null) {
            return new OwnerAnswer.Unavailable(reply.status() == 0 ? "NO_RESPONSE" : "HTTP_" + reply.status());
        }
        String identity = text(reply.body(), "identity");
        if ("MISMATCH".equals(identity)) {
            return new OwnerAnswer.Mismatch();
        }
        if ("UNRECORDED".equals(identity)) {
            return new OwnerAnswer.Unrecorded();
        }
        JsonNode stored = reply.body().get(field);
        if (!"MATCH".equals(identity) || stored == null || stored.isNull()) {
            return new OwnerAnswer.Unavailable("UNREADABLE_RESPONSE");
        }
        return match.apply(stored);
    }

    private Reply get(RestClient client, String template, Object... variables) {
        try {
            RestClient.RequestHeadersSpec<?> request =
                    client.method(HttpMethod.GET).uri(template, variables);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                byte[] bytes = response.getBody().readAllBytes();
                return new Reply(status, parse(bytes));
            });
        } catch (RestClientException e) {
            // Connection refused, reset or timed out: nothing is known.
            return new Reply(0, null);
        }
    }

    private JsonNode parse(byte[] bytes) {
        try {
            return bytes.length == 0 ? null : json.readTree(bytes);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private record Reply(int status, JsonNode body) {}
}
