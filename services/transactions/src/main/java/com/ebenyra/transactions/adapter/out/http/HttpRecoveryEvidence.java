package com.ebenyra.transactions.adapter.out.http;

import com.ebenyra.platform.FenceProperties;
import com.ebenyra.platform.TransportPolicy;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import java.net.http.HttpClient;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Hands the evidence of a recovery to the control plane with the credential that this service holds
 * there. A refusal or an outage is reported, never hidden and never retried here: what happened is kept
 * in the database of this service, and the next call states it again.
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
            control.post()
                    .uri("/v1/recovery-control/incidents/{incident}/evidence", incidentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("statement", Base64.getEncoder().encodeToString(statement)))
                    .retrieve()
                    .toBodilessEntity();
            return new Receipt(true, "KEPT");
        } catch (RestClientResponseException e) {
            // An error of the control plane itself is an outage, which can be tried again; only its answer to the
            // statement is a refusal.
            return new Receipt(
                    false,
                    (e.getStatusCode().is5xxServerError() ? "UNAVAILABLE_" : "REFUSED_")
                            + e.getStatusCode().value());
        } catch (RestClientException e) {
            return new Receipt(false, "UNREACHABLE");
        }
    }
}
