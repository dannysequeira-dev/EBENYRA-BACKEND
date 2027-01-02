package com.ebenyra.playeraccount.adapter.out.identity;

import com.ebenyra.playeraccount.application.port.RequesterAuthority;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/**
 * The question about the author of a change, asked of S02 with the token of this workload. Without an address, without
 * an answer or with one that cannot be read, the answer is UNKNOWN: nothing is executed on it.
 */
public final class HttpIdentityAuthority implements RequesterAuthority {

    private static final Logger LOG = LoggerFactory.getLogger(HttpIdentityAuthority.class);

    private record Standing(UUID decisionId, String status) {}

    private final RestClient client;

    public HttpIdentityAuthority(String url, String token) {
        if (url == null || url.isBlank()) {
            this.client = null;
            return;
        }
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.client = RestClient.builder()
                .baseUrl(url)
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + token)
                .build();
    }

    @Override
    public Answer ask(String requester, List<String> permissions, UUID tenantId, UUID bookId) {
        long sentAt = System.nanoTime();
        Standing standing = standing(requester, permissions, tenantId, bookId);
        Decision decision = Decision.UNKNOWN;
        if (standing != null && "AUTHORIZED".equals(standing.status())) {
            decision = Decision.AUTHORIZED;
        } else if (standing != null && "DENIED".equals(standing.status())) {
            decision = Decision.DENIED;
        }
        return new Answer(decision, sentAt, standing == null ? null : standing.decisionId());
    }

    private Standing standing(String requester, List<String> permissions, UUID tenantId, UUID bookId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            return null;
        }
        try {
            Map<String, Object> question = new LinkedHashMap<>();
            question.put("scopeKind", "BOOK");
            question.put("tenantId", tenantId);
            question.put("bookId", bookId);
            question.put("subject", UUID.fromString(requester));
            question.put("permissions", permissions);
            return client.post()
                    .uri("/internal/v1/identity/standing-authority")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(question)
                    .retrieve()
                    .body(Standing.class);
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The identity service did not answer: {}",
                    unavailable.getClass().getSimpleName());
            return null;
        }
    }
}
