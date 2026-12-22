package com.ebenyra.transactions.integration.http;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.recoveryadmission.FenceLease;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.RecoveryEpochHeaderFilter;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.StepCommand;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import com.ebenyra.transactions.domain.service.ports.output.SagaSteps;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Executes one saga step against its owning service and classifies what is then known. It refuses to
 * run inside a database transaction: a remote call must never hold one open.
 */
public final class HttpSagaSteps implements SagaSteps {

    /** Authentication, throttling and server failures say nothing about the command itself. */
    private static final Set<Integer> TEMPORARY = Set.of(401, 403, 408, 425, 429);

    private static final String WALLET = "/internal/v1/wallets/{wallet}";

    private final RestClient wallet;
    private final RestClient ledger;
    private final JsonMapper json;
    private final FenceMonitor fence;

    /** The credentials are separate values so that no object that prints them travels further. */
    public HttpSagaSteps(
            URI walletUrl,
            String walletToken,
            URI ledgerUrl,
            String ledgerToken,
            Duration connectTimeout,
            Duration readTimeout,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport,
            FenceMonitor fence) {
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
        this.fence = fence;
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

    /** A journal line as the Ledger reads it. */
    private record Line(String account, String accountRef, String side, String amount) {}

    /** The recovery context of the run, bound for the length of one send. */
    private record ReassertionContext(UUID incidentId, long epoch) {}

    private static final ScopedValue<ReassertionContext> REASSERTION = ScopedValue.newInstance();

    private static final String MODE_HEADER = "Ebenyra-Recovery-Mode";

    @Override
    public StepResult reassert(MoneyOperation operation, StepCommand command, UUID incidentId, long epoch) {
        return ScopedValue.where(REASSERTION, new ReassertionContext(incidentId, epoch))
                .call(() -> execute(operation, command));
    }

    @Override
    public StepResult execute(MoneyOperation operation, StepCommand command) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote step must not run inside a database transaction");
        }
        String commandKey = operation.commandKey();
        return switch (command) {
            case StepCommand.VerifyWallet verify -> verifyWallet(operation);
            case StepCommand.PlaceHold hold -> hold(operation, commandKey, hold);
            case StepCommand.BindHold bind -> bind(operation, commandKey, bind);
            case StepCommand.PostJournal post -> postJournal(operation, commandKey, post);
            case StepCommand.ReverseJournal reverse -> reverseJournal(operation, commandKey, reverse);
            case StepCommand.Capture capture -> capture(operation, commandKey, capture);
            case StepCommand.Credit credit -> credit(operation, commandKey, credit);
            case StepCommand.Release release -> release(operation, commandKey, release);
        };
    }

    private StepResult verifyWallet(MoneyOperation operation) {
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

    private StepResult hold(MoneyOperation operation, String commandKey, StepCommand.PlaceHold hold) {
        Map<String, Object> body = command(operation, commandKey);
        body.put("holdId", hold.holdId());
        body.put("amount", hold.amount().toAmountString());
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

    private StepResult bind(MoneyOperation operation, String commandKey, StepCommand.BindHold bind) {
        return walletReceipt(exchange(
                wallet,
                HttpMethod.POST,
                command(operation, commandKey),
                WALLET + "/holds/{hold}/binding",
                operation.walletId(),
                bind.holdId()));
    }

    private StepResult capture(MoneyOperation operation, String commandKey, StepCommand.Capture capture) {
        Map<String, Object> body = command(operation, commandKey);
        body.put("journalId", capture.journalId());
        body.put("capture", capture.capture().toAmountString());
        body.put("release", capture.release().toAmountString());
        body.put("credit", capture.credit().toAmountString());
        body.put("currency", operation.currency().code());
        return walletReceipt(exchange(
                wallet,
                HttpMethod.POST,
                body,
                WALLET + "/holds/{hold}/capture",
                operation.walletId(),
                capture.holdId()));
    }

    private StepResult release(MoneyOperation operation, String commandKey, StepCommand.Release release) {
        return walletReceipt(exchange(
                wallet,
                HttpMethod.POST,
                command(operation, commandKey),
                WALLET + "/holds/{hold}/release",
                operation.walletId(),
                release.holdId()));
    }

    private StepResult credit(MoneyOperation operation, String commandKey, StepCommand.Credit credit) {
        Map<String, Object> body = command(operation, commandKey);
        body.put("journalId", credit.journalId());
        body.put("amount", credit.amount().toAmountString());
        body.put("currency", operation.currency().code());
        return walletReceipt(exchange(wallet, HttpMethod.POST, body, WALLET + "/credits", operation.walletId()));
    }

    private StepResult postJournal(MoneyOperation operation, String postingKey, StepCommand.PostJournal post) {
        Map<String, Object> body = scope(operation);
        body.put("postingKey", postingKey);
        body.put("operationId", operation.id());
        body.put("currency", operation.currency().code());
        body.put("intentHash", operation.payloadHash());
        // Only a settlement settles a reservation: the Ledger accepts one per reservation.
        if (operation.type().settles()) {
            body.put("reservationId", operation.reservationId());
        }
        body.put(
                "lines",
                post.lines().stream()
                        .map(line -> new Line(
                                line.account(),
                                line.accountRef(),
                                line.side(),
                                line.amount().toAmountString()))
                        .toList());
        return journalReceipt(exchange(ledger, HttpMethod.POST, body, "/internal/v1/journals"));
    }

    private StepResult reverseJournal(MoneyOperation operation, String postingKey, StepCommand.ReverseJournal reverse) {
        Map<String, Object> body = scope(operation);
        body.put("postingKey", postingKey);
        body.put("operationId", operation.id());
        body.put("intentHash", operation.payloadHash());
        return journalReceipt(exchange(
                ledger,
                HttpMethod.POST,
                body,
                "/internal/v1/journals/{journal}/reversal",
                reverse.originalJournalId()));
    }

    private static Map<String, Object> scope(MoneyOperation operation) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", operation.scope().tenantId());
        body.put("bookId", operation.scope().bookId());
        return body;
    }

    private static Map<String, Object> command(MoneyOperation operation, String commandKey) {
        Map<String, Object> body = scope(operation);
        body.put("commandKey", commandKey);
        body.put("operationId", operation.id());
        body.put("intentHash", operation.payloadHash());
        return body;
    }

    private static StepResult walletReceipt(Reply reply) {
        return walletReceipt(reply, REASSERTION.isBound());
    }

    /** Classifies the answer of a Wallet effect command. Package private so that a test can state each answer. */
    static StepResult classifyWalletAnswer(int status, JsonNode body, boolean reasserting) {
        return walletReceipt(new Reply(status, body), reasserting);
    }

    private static StepResult walletReceipt(Reply reply, boolean reasserting) {
        // The Wallet answers a denial of a reasserted effect as a deferral and records nothing of it (it never
        // stores a denial of a reassertion). That is a refusal of the owner, which a person must decide, and not a
        // missing answer: retrying it would only be denied again.
        if (reasserting && reply.isDeferredDenial()) {
            return new StepResult.Refused(reply.deferredReason());
        }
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
        // A reassertion must not adopt a later recovery lease. Select the lease once, check that it
        // belongs to the original run, and use that same lease for the effect's epoch header.
        boolean reasserting = REASSERTION.isBound();
        Optional<FenceLease> lease = fence.lease();
        if (reasserting) {
            ReassertionContext expected = REASSERTION.get();
            lease = lease.filter(held -> held.permits(AdmissionMode.REASSERT)
                    && held.epoch() == expected.epoch()
                    && expected.incidentId().toString().equals(held.statement().incident()));
        } else if (method != HttpMethod.GET) {
            lease = lease.filter(held -> held.permits(AdmissionMode.REGULAR));
        }
        // Regular reads retain their existing behavior. Without a matching lease, no reassertion
        // or other effect is sent, and the step is classified as unknown.
        if ((reasserting || method != HttpMethod.GET) && lease.isEmpty()) {
            return new Reply(0, null);
        }
        try {
            RestClient.RequestBodySpec request = client.method(method).uri(template, variables);
            lease.filter(held -> method != HttpMethod.GET)
                    .ifPresent(held -> request.header(RecoveryEpochHeaderFilter.HEADER, Long.toString(held.epoch())));
            if (reasserting && method != HttpMethod.GET) {
                request.header(MODE_HEADER, AdmissionMode.REASSERT.name());
            }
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

        /** The Wallet's own code for a reasserted effect that it denied and did not record. */
        boolean isDeferredDenial() {
            return status == 503 && "REASSERT_DEFERRED".equals(text("code"));
        }

        /** The reason of the denial when the Wallet states it, otherwise the code itself. */
        String deferredReason() {
            String message = text("message");
            String marker = "denied: ";
            int at = message == null ? -1 : message.indexOf(marker);
            String reason =
                    at < 0 ? "" : message.substring(at + marker.length()).strip();
            return reason.matches("[A-Za-z0-9._+-]{1,64}") ? reason : "REASSERT_DEFERRED";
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
            String code = text("code");
            return new StepResult.Unknown(
                    status == 0 ? "NO_RESPONSE" : "HTTP_" + status + (code == null ? "" : "_" + code));
        }
    }
}
