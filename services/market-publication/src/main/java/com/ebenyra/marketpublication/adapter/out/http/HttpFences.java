package com.ebenyra.marketpublication.adapter.out.http;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketpublication.application.port.FenceSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The publication fences of S01, with this service's own read-only credential. */
public final class HttpFences implements FenceSource {

    private final RestClient client;
    private final URI url;
    private final JsonMapper json;

    public HttpFences(URI url, String token, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("A fenced deployment needs the URL and credential of the fence owner");
        }
        transport.requireSecureTarget(url);
        HttpClient http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(2));
        this.url = url;
        this.client = builder.clone()
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        this.json = json;
    }

    @Override
    public Answer pull(List<Scope> books) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call inside a transaction");
        }
        // One parameter for a page, so that a full page stays within the header limit of the owner.
        String named = String.join(
                ",", books.stream().map(b -> b.tenantId() + "/" + b.bookId()).toList());
        byte[] body = client.get()
                .uri(URI.create(url + "/internal/v1/tenancy/fences?book=" + named))
                .retrieve()
                .body(byte[].class);
        JsonNode answer = json.readTree(body);
        long epoch = answer.path("securityEpoch").asLong(0);
        if (epoch < 1 || !answer.path("fences").isArray()) {
            throw new IllegalStateException("The fence answer is unreadable");
        }
        List<Stated> fences = new ArrayList<>();
        for (JsonNode fence : answer.path("fences")) {
            long version = fence.path("version").asLong(0);
            if (version < 1) {
                throw new IllegalStateException("The fence answer is unreadable");
            }
            fences.add(new Stated(
                    new Scope(
                            UUID.fromString(fence.path("tenantId").asString("")),
                            UUID.fromString(fence.path("bookId").asString(""))),
                    version,
                    // Anything but OPEN blocks.
                    "OPEN".equals(fence.path("state").asString(""))));
        }
        return new Answer(epoch, fences);
    }
}
