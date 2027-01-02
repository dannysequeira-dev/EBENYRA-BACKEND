package com.ebenyra.tradingoperations.adapter.out.http;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/** Asks S02 for standing authority with this service's own credential. Without an address every answer is UNKNOWN. */
public final class HttpPersonAuthority implements PersonAuthority {

    private static final Logger LOG = LoggerFactory.getLogger(HttpPersonAuthority.class);
    private static final List<String> PRICING = List.of("trading:instruct", "trading:publish");

    private record Standing(String status) {}

    private final RestClient client;

    public HttpPersonAuthority(URI url, String token, RestClient.Builder builder, TransportPolicy transport) {
        if (url == null || url.toString().isBlank() || token == null || token.isBlank()) {
            this.client = null;
            return;
        }
        transport.requireSecureTarget(url);
        var factory = new JdkClientHttpRequestFactory(transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.client = builder.clone()
                .requestFactory(factory)
                .baseUrl(url.toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    @Override
    public Answer ask(Scope scope, String person) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call must not run inside a database transaction");
        }
        if (client == null) {
            return Answer.UNKNOWN;
        }
        try {
            Map<String, Object> question = new LinkedHashMap<>();
            question.put("scopeKind", "BOOK");
            question.put("tenantId", scope.tenantId());
            question.put("bookId", scope.bookId());
            question.put("subject", UUID.fromString(person));
            question.put("permissions", PRICING);
            Standing standing = client.post()
                    .uri("/internal/v1/identity/standing-authority")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(question)
                    .retrieve()
                    .body(Standing.class);
            if (standing != null && "AUTHORIZED".equals(standing.status())) {
                return Answer.AUTHORIZED;
            }
            return standing != null && "DENIED".equals(standing.status()) ? Answer.DENIED : Answer.UNKNOWN;
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The identity service did not answer: {}",
                    unavailable.getClass().getSimpleName());
            return Answer.UNKNOWN;
        }
    }
}
