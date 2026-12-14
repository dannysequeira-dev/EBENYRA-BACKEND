package com.ebenyra.infrastructure.recoveryadmission;

import static com.ebenyra.infrastructure.recoveryadmission.LeaseSource.WATERMARK_REGRESSION;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks the control plane for a signed state. It never runs inside a database transaction, because a
 * transaction would be held open for a remote call.
 */
public final class HttpFenceLeaseClient implements LeaseSource {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final FenceProperties properties;
    private final HttpClient client;
    private final URI endpoint;

    public HttpFenceLeaseClient(FenceProperties properties, TransportPolicy transport) {
        this.properties = properties;
        this.endpoint = properties.controlUrl().resolve("/v1/recovery-control/leases");
        transport.requireSecureTarget(endpoint);
        this.client = transport
                .configure(HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(properties.requestTimeout()))
                .build();
    }

    @Override
    public Answer request(String challenge, GateView.State gate) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A lease is never requested inside a database transaction");
        }
        String body = JSON.writeValueAsString(Map.of(
                "service", properties.service(),
                "challenge", challenge,
                "gateEpoch", gate.epoch(),
                "gatePhase", gate.phase(),
                "watermark", gate.watermark()));
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(properties.requestTimeout())
                .header("Authorization", "Bearer " + properties.token())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 409 && refusesForRegression(response.body())) {
                throw new Problem(
                        ErrorKind.CONFLICT,
                        WATERMARK_REGRESSION,
                        "The control plane refused the lease: the watermark is behind the floor of the epoch",
                        false);
            }
            if (response.statusCode() != 200) {
                throw unavailable();
            }
            return answer(JSON.readTree(response.body()));
        } catch (Problem refused) {
            throw refused;
        } catch (IOException | RuntimeException e) {
            // Also an answer that is not what the control plane sends: it is no state.
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    /** Only a problem document that carries exactly this code is the refusal; any other body is no answer. */
    private static boolean refusesForRegression(String body) {
        try {
            JsonNode code = JSON.readTree(body).get("code");
            return code != null && WATERMARK_REGRESSION.equals(code.asString());
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    private static Answer answer(JsonNode body) {
        JsonNode statement = body.get("statement");
        JsonNode signature = body.get("signature");
        if (statement == null || signature == null) {
            throw unavailable();
        }
        JsonNode reopening = body.get("reopening");
        if (reopening == null || reopening.isNull()) {
            return new Answer(statement.asString(), signature.asString(), null);
        }
        JsonNode trust = reopening.get("trustDocument");
        List<ReopeningVerifier.Approval> approvals = new ArrayList<>();
        for (JsonNode approval : reopening.get("approvals")) {
            approvals.add(new ReopeningVerifier.Approval(
                    approval.get("statement").asString(),
                    approval.get("signature").asString()));
        }
        return new Answer(
                statement.asString(),
                signature.asString(),
                new ReopeningVerifier.Proof(
                        trust.get("document").asString(),
                        trust.get("technicalRootKey").asString(),
                        trust.get("technicalSignature").asString(),
                        trust.get("financialRootKey").asString(),
                        trust.get("financialSignature").asString(),
                        approvals));
    }

    private static Problem unavailable() {
        return new Problem(
                ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "The control plane did not answer", true);
    }
}
