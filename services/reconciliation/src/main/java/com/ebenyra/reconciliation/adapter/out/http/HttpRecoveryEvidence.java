package com.ebenyra.reconciliation.adapter.out.http;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.recoveryadmission.FenceProperties;
import com.ebenyra.reconciliation.application.port.RecoveryControlEvidence;
import com.ebenyra.reconciliation.domain.RecoveryRunEvidence;
import java.net.http.HttpClient;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Hands the evidence of a recovery run to the control plane with the credential that this service
 * holds there. A refusal or an outage is reported, never hidden, and never retried here: the evidence
 * stays in the run, and a later run states it again.
 */
public final class HttpRecoveryEvidence implements RecoveryControlEvidence {

    private final RestClient control;

    public HttpRecoveryEvidence(FenceProperties properties, RestClient.Builder builder, TransportPolicy transport) {
        transport.requireSecureTarget(properties.controlUrl());
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.requestTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.requestTimeout());
        this.control = builder.requestFactory(factory)
                .baseUrl(properties.controlUrl().toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.token())
                .build();
    }

    @Override
    public Receipt submit(UUID incidentId, byte[] statement) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The control plane must not be called inside a database transaction");
        }
        try {
            ResponseEntity<Map<String, Object>> answer = control.post()
                    .uri("/v1/recovery-control/incidents/{incident}/evidence", incidentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("statement", Base64.getEncoder().encodeToString(statement)))
                    .retrieve()
                    .toEntity(new ParameterizedTypeReference<Map<String, Object>>() {});
            return judge(answer.getStatusCode().value(), answer.getBody(), Digests.sha256Hex(statement));
        } catch (RestClientResponseException e) {
            // Only a problem document of the control plane that carries a code is its refusal of the statement.
            // Anything else, as a proxy gives it, is an outage that can be tried again.
            return failure(e.getStatusCode().value(), problemOf(e));
        } catch (RestClientException e) {
            return new Receipt(false, "UNREACHABLE");
        }
    }

    @Override
    public Ticket ticket(UUID incidentId, Scope scope) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The control plane must not be called inside a database transaction");
        }
        try {
            ResponseEntity<Map<String, Object>> answer = control.post()
                    .uri("/v1/recovery-control/incidents/{incident}/runs", incidentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "tenantId",
                            scope.tenantId().toString(),
                            "bookId",
                            scope.bookId().toString()))
                    .retrieve()
                    .toEntity(new ParameterizedTypeReference<Map<String, Object>>() {});
            return judgeTicket(answer.getStatusCode().value(), answer.getBody(), incidentId, scope);
        } catch (RestClientResponseException e) {
            return new Ticket(
                    false, 0, failure(e.getStatusCode().value(), problemOf(e)).detail());
        } catch (RestClientException e) {
            return new Ticket(false, 0, "UNREACHABLE");
        }
    }

    /**
     * Only a ticket of this incident and this scope, of at least 1, is a ticket. Anything else, as an empty answer or
     * a redirect from a proxy, is not.
     */
    static Ticket judgeTicket(int status, Map<String, Object> body, UUID incidentId, Scope scope) {
        if (status != 200) {
            return new Ticket(false, 0, "UNEXPECTED_" + status);
        }
        if (body == null
                || !incidentId.toString().equals(body.get("incidentId"))
                || !RecoveryRunEvidence.scopeOf(scope).equals(body.get("scope"))
                || !(body.get("runSequence") instanceof Number number)
                || number.longValue() < 1
                || number.longValue() != number.doubleValue()) {
            return new Ticket(false, 0, "UNEXPECTED_TICKET");
        }
        return new Ticket(true, number.longValue(), "ISSUED");
    }

    private static Map<String, Object> problemOf(RestClientResponseException e) {
        HttpHeaders headers = e.getResponseHeaders();
        MediaType type = headers == null ? null : headers.getContentType();
        boolean json = type != null
                && (MediaType.APPLICATION_JSON.isCompatibleWith(type)
                        || MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(type));
        if (!json) {
            return null;
        }
        try {
            return e.getResponseBodyAs(new ParameterizedTypeReference<Map<String, Object>>() {});
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * A 4xx is a refusal, which is final, only when it is a problem document of the control plane with a
     * code. Any other answer, as 401, 407, 408 or 429 from a proxy or an HTML page, is an outage.
     */
    static Receipt failure(int status, Map<String, Object> problem) {
        boolean refusal = status >= 400
                && status < 500
                && problem != null
                && problem.get("code") instanceof String code
                && !code.isBlank();
        return new Receipt(false, (refusal ? "REFUSED_" : "UNAVAILABLE_") + status);
    }

    /**
     * Only the receipt of the control plane for exactly this statement means that it was kept. An empty
     * answer, a redirect or a receipt of other bytes, as a proxy or a maintenance page may give, is not.
     */
    static Receipt judge(int status, Map<String, Object> body, String expectedDigest) {
        if (status != 200) {
            return new Receipt(false, "UNEXPECTED_" + status);
        }
        if (body == null || !expectedDigest.equals(body.get("digest"))) {
            return new Receipt(false, "UNEXPECTED_RECEIPT");
        }
        return new Receipt(true, "KEPT");
    }
}
