package com.ebenyra.transactions;

import com.ebenyra.money.Money;
import com.ebenyra.platform.CorrelationFilter;
import com.ebenyra.platform.TransportPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Executes one saga step against its owning service and classifies what is then known. Command keys
 * are derived from the operation and step, so every retry is the same command.
 */
@Component
public final class DownstreamClient {

    /** Authentication, throttling and server failures say nothing about the command itself. */
    private static final Set<Integer> TEMPORARY = Set.of(401, 403, 408, 425, 429);

    private static final String WALLET = "/internal/v1/wallets/{wallet}";

    private final RestClient wallet;
    private final RestClient ledger;
    private final JsonMapper json;

    public DownstreamClient(
            DownstreamProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        transport.requireSecureTarget(properties.walletUrl());
        transport.requireSecureTarget(properties.ledgerUrl());
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        this.wallet = client(builder.clone(), factory, properties.walletUrl(), properties.walletToken());
        this.ledger = client(builder.clone(), factory, properties.ledgerUrl(), properties.ledgerToken());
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

    public StepResult execute(Operation operation, Step step) {
        String commandKey = operation.id() + ":" + step;
        return switch (step) {
            case WALLET_VERIFY -> verifyWallet(operation);
            case WALLET_HOLD -> hold(operation, commandKey);
            case LEDGER_POST -> postJournal(operation, commandKey);
            case LEDGER_REVERSE -> reverseJournal(operation, commandKey);
            case WALLET_CAPTURE -> capture(operation, commandKey);
            case WALLET_CREDIT -> credit(operation, commandKey);
            case WALLET_RELEASE -> release(operation, commandKey);
            case DONE -> throw new IllegalStateException("There is nothing to execute");
        };
    }

    private StepResult verifyWallet(Operation operation) {
        Reply reply = exchange(
                wallet,
                HttpMethod.GET,
                null,
                WALLET + "?tenantId={tenant}&bookId={book}",
                operation.walletId(),
                operation.scope().tenantId(),
                operation.scope().bookId());
        if (reply.isWalletNotFound()) {
            return new StepResult.Refused("WALLET_NOT_FOUND");
        }
        if (!reply.isSuccess()) {
            return reply.failure();
        }
        if (!operation.currency().code().equals(reply.text("currency"))) {
            return new StepResult.Refused("CURRENCY_MISMATCH");
        }
        return new StepResult.Applied(null, operation.walletId().toString());
    }

    private StepResult hold(Operation operation, String commandKey) {
        Map<String, Object> body = command(operation, commandKey);
        // A reversal secures the funds to take back under its own hold.
        boolean reversal = operation.type() == OperationType.REVERSE;
        body.put("holdId", reversal ? operation.id() : operation.reservationId());
        body.put(
                "amount",
                reversal
                        ? Money.ofMinor(operation.currency(), operation.net()).toAmountString()
                        : operation.amount().toAmountString());
        body.put("currency", operation.currency().code());
        Reply reply = exchange(wallet, HttpMethod.POST, body, WALLET + "/holds", operation.walletId());
        // An allowlist: besides a recorded DENIED receipt, only these prove that no hold exists. The
        // Wallet looks up its receipt first, so neither can follow a hold that did commit.
        if (reply.isWalletNotFound()) {
            return new StepResult.Refused("WALLET_NOT_FOUND");
        }
        if (reply.status() == 409 && "CURRENCY_MISMATCH".equals(reply.text("code"))) {
            return new StepResult.Refused("CURRENCY_MISMATCH");
        }
        return walletReceipt(reply);
    }

    private StepResult capture(Operation operation, String commandKey) {
        Map<String, Object> body = command(operation, commandKey);
        boolean reversal = operation.type() == OperationType.REVERSE;
        Money zero = Money.zero(operation.currency());
        Money taken = reversal ? Money.ofMinor(operation.currency(), operation.net()) : operation.capture();
        body.put("journalId", operation.journalId());
        body.put("capture", taken.toAmountString());
        // Partial capture is disabled, so nothing is ever released here (ADR-002).
        body.put("release", zero.toAmountString());
        body.put("credit", (reversal ? zero : operation.credit()).toAmountString());
        body.put("currency", operation.currency().code());
        UUID holdId = reversal ? operation.id() : operation.reservationId();
        return walletReceipt(exchange(
                wallet, HttpMethod.POST, body, WALLET + "/holds/{hold}/capture", operation.walletId(), holdId));
    }

    private StepResult release(Operation operation, String commandKey) {
        return walletReceipt(exchange(
                wallet,
                HttpMethod.POST,
                command(operation, commandKey),
                WALLET + "/holds/{hold}/release",
                operation.walletId(),
                operation.reservationId()));
    }

    private StepResult credit(Operation operation, String commandKey) {
        Map<String, Object> body = command(operation, commandKey);
        Money amount = operation.type() == OperationType.REVERSE
                ? Money.ofMinor(operation.currency(), Math.negateExact(operation.net()))
                : operation.amount();
        body.put("journalId", operation.journalId());
        body.put("amount", amount.toAmountString());
        body.put("currency", operation.currency().code());
        return walletReceipt(exchange(wallet, HttpMethod.POST, body, WALLET + "/credits", operation.walletId()));
    }

    private StepResult postJournal(Operation operation, String postingKey) {
        Map<String, Object> body = scope(operation);
        body.put("postingKey", postingKey);
        body.put("operationId", operation.id());
        body.put("currency", operation.currency().code());
        body.put("lines", Postings.of(operation));
        return journalReceipt(exchange(ledger, HttpMethod.POST, body, "/internal/v1/journals"));
    }

    private StepResult reverseJournal(Operation operation, String postingKey) {
        Map<String, Object> body = scope(operation);
        body.put("postingKey", postingKey);
        body.put("operationId", operation.id());
        return journalReceipt(exchange(
                ledger,
                HttpMethod.POST,
                body,
                "/internal/v1/journals/{journal}/reversal",
                operation.originalJournalId()));
    }

    private static Map<String, Object> scope(Operation operation) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", operation.scope().tenantId());
        body.put("bookId", operation.scope().bookId());
        return body;
    }

    private static Map<String, Object> command(Operation operation, String commandKey) {
        Map<String, Object> body = scope(operation);
        body.put("commandKey", commandKey);
        body.put("operationId", operation.id());
        return body;
    }

    private static StepResult walletReceipt(Reply reply) {
        if (!reply.isSuccess()) {
            return reply.failure();
        }
        return switch (String.valueOf(reply.text("status"))) {
            case "APPLIED" -> new StepResult.Applied(null, reply.text("movementId"));
            case "DENIED" -> new StepResult.Refused(reply.text("reason"));
            default -> new StepResult.Unknown("UNREADABLE_RESPONSE");
        };
    }

    private static StepResult journalReceipt(Reply reply) {
        if (!reply.isSuccess()) {
            return reply.failure();
        }
        String id = reply.text("journalId");
        if (id == null) {
            return new StepResult.Unknown("UNREADABLE_RESPONSE");
        }
        return new StepResult.Applied(UUID.fromString(id), id);
    }

    /** URI templates keep identifiers out of metric tags. */
    private Reply exchange(RestClient client, HttpMethod method, Object body, String template, Object... variables) {
        try {
            RestClient.RequestBodySpec request = client.method(method).uri(template, variables);
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            if (body != null) {
                request.contentType(MediaType.APPLICATION_JSON).body(body);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                byte[] bytes = response.getBody().readAllBytes();
                return new Reply(status, parse(bytes));
            });
        } catch (RestClientException e) {
            // Connection refused, reset or timed out: the effect may or may not have happened.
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

    private record Reply(int status, JsonNode body) {

        /** Only the owner's own error code proves absence; a stray 404 from a bad route does not. */
        boolean isWalletNotFound() {
            return status == 404 && "NOT_FOUND".equals(text("code"));
        }

        boolean isSuccess() {
            return status >= 200 && status < 300 && body != null;
        }

        String text(String field) {
            JsonNode node = body == null ? null : body.get(field);
            return node == null || node.isNull() ? null : node.asString();
        }

        /** The classification for any step that may follow a durable effect. */
        StepResult failure() {
            if (status >= 400 && status < 500 && !TEMPORARY.contains(status)) {
                String code = text("code");
                return new StepResult.Blocked(code == null ? "HTTP_" + status : code);
            }
            return new StepResult.Unknown(status == 0 ? "NO_RESPONSE" : "HTTP_" + status);
        }
    }
}
