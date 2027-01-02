package com.ebenyra.infrastructure.delegatedcontext;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** GET /internal/v1/identity/jwks with the credential of this workload. */
public final class HttpKeySource implements KeySource {

    private record Body(long epoch, long time, List<Map<String, Object>> keys) {}

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final URI address;
    private final String token;

    public HttpKeySource(URI address, String token) {
        this.address = address;
        this.token = token;
    }

    @Override
    public Answer fetch() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call inside a transaction");
        }
        // Above 4 s the answer is useless for the clock.
        HttpRequest request = HttpRequest.newBuilder(address)
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("The key set was refused: " + response.statusCode());
            }
            Body body = json.readValue(response.body(), new TypeReference<Body>() {});
            return new Answer(body.epoch(), Instant.ofEpochMilli(body.time()), body.keys());
        } catch (IOException e) {
            throw new IllegalStateException("The key set could not be read", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The key set could not be read", e);
        }
    }
}
