package com.ebenyra.tradingoperations.adapter.out.http;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.application.port.Publications;
import com.ebenyra.tradingoperations.domain.Instruction;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks S14 to publish a calculation. Only a refusal that S14 states itself fails an instruction; anything else leaves
 * the outcome unknown and is asked again under the same key.
 */
public final class HttpPublications implements Publications {

    private static final Logger LOG = LoggerFactory.getLogger(HttpPublications.class);

    private final RestClient client;
    private final JsonMapper json;

    public HttpPublications(
            URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("The owner URL and credential are required");
        }
        transport.requireSecureTarget(url);
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.client = builder.clone()
                .requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        this.json = json;
    }

    @Override
    public Outcome publish(Scope scope, Instruction instruction) {
        return send("/internal/v1/publications", scope, instruction);
    }

    @Override
    public Outcome withdraw(Scope scope, Instruction instruction) {
        return send("/internal/v1/publications/withdrawals", scope, instruction);
    }

    private Outcome send(String path, Scope scope, Instruction instruction) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call must not run inside a database transaction");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", scope.tenantId());
        body.put("bookId", scope.bookId());
        body.put("generationId", instruction.generationId());
        body.put("expectedBoardRevision", instruction.publication().expectedBoardRevision());
        body.put("idempotencyKey", "trading-publish-" + instruction.id());
        body.put("reason", instruction.reason());
        if (!instruction.publication().mainLines().isEmpty()) {
            body.put("mainLines", instruction.publication().mainLines());
        }
        try {
            var request = client.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(body));
            String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
            if (correlationId != null) {
                request.header(CorrelationFilter.HEADER, correlationId);
            }
            return request.exchange((sent, response) -> {
                int status = response.getStatusCode().value();
                JsonNode answer = json.readTree(response.getBody().readAllBytes());
                if (status == 200
                        && instruction
                                .generationId()
                                .toString()
                                .equals(answer.path("generationId").asString(""))) {
                    return new Outcome.Published();
                }
                String code = answer.path("code").asString("");
                if (refusal(status, code) && !answer.path("retryable").asBoolean(false)) {
                    return new Outcome.Refused(code);
                }
                LOG.warn("No outcome for instruction {}: publication answered {} {}", instruction.id(), status, code);
                // Named apart: a price that the fence keeps out does not wait without end.
                if (status == 503 && "FENCE_UNCONFIRMED".equals(code)) {
                    throw new Problem(ErrorKind.UNAVAILABLE, code, "The publication fence is not confirmed", true);
                }
                throw unavailable();
            });
        } catch (RestClientException | JacksonException | IllegalArgumentException failed) {
            LOG.warn(
                    "No outcome for instruction {}: {}",
                    instruction.id(),
                    failed.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static boolean refusal(int status, String code) {
        if (status == 404) {
            return "NOT_FOUND".equals(code);
        }
        return (status == 400 || status == 409)
                && !code.isBlank()
                && !"IDEMPOTENCY_CONFLICT".equals(code)
                // The owner stored nothing under the key: an earlier attempt may still succeed.
                && !"DUPLICATE_EFFECT".equals(code);
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "PUBLICATION_UNAVAILABLE", "The owner gave no usable answer", true);
    }
}
