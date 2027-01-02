package com.ebenyra.tenancypolicy.adapter.out.identity;

import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import com.ebenyra.tenancypolicy.application.port.OperatorChangeEffects;
import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/**
 * The questions that S01 asks S02 about people, with the token of this workload. Without an address, without an answer
 * or with one that cannot be read, the answer is UNKNOWN: nothing is executed on it.
 */
public final class HttpIdentityAuthority implements RequesterAuthority, AdministratorDirectory, OperatorChangeEffects {

    private static final Logger LOG = LoggerFactory.getLogger(HttpIdentityAuthority.class);
    private static final String BASE = "/internal/v1/identity";
    /** A permission of S01 in tenant scope: the question whose answer carries the number of administrators. */
    private static final String COUNTING = "tenancy:org.write";

    private record Standing(UUID decisionId, String status, Integer administrators) {}

    private record Effects(Boolean permitted) {}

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
    public RequesterAuthority.Answer ask(
            String requester, String permission, String scopeKind, UUID tenantId, UUID bookId) {
        long sentAt = System.nanoTime();
        Standing standing = standing(requester, permission, scopeKind, tenantId, bookId);
        Decision decision = Decision.UNKNOWN;
        if (standing != null && "AUTHORIZED".equals(standing.status())) {
            decision = Decision.AUTHORIZED;
        } else if (standing != null && "DENIED".equals(standing.status())) {
            decision = Decision.DENIED;
        }
        return new RequesterAuthority.Answer(decision, sentAt, standing == null ? null : standing.decisionId());
    }

    @Override
    public Count usable(UUID tenantId, String requester) {
        long sentAt = System.nanoTime();
        Standing standing = standing(requester, COUNTING, "TENANT", tenantId, null);
        OptionalInt usable = standing == null || standing.administrators() == null
                ? OptionalInt.empty()
                : OptionalInt.of(standing.administrators());
        return new Count(usable, sentAt);
    }

    @Override
    public OperatorChangeEffects.Answer ask(UUID tenantId, UUID bookId, UUID operatorId) {
        long sentAt = System.nanoTime();
        Effects effects = post(
                "/operator-change-effects",
                Map.of("tenantId", tenantId, "bookId", bookId, "operatorId", operatorId),
                Effects.class);
        Effect effect = Effect.UNKNOWN;
        if (effects != null && effects.permitted() != null) {
            effect = effects.permitted() ? Effect.PERMITTED : Effect.INCOMPATIBLE;
        }
        return new OperatorChangeEffects.Answer(effect, sentAt);
    }

    private Standing standing(String requester, String permission, String scopeKind, UUID tenantId, UUID bookId) {
        UUID subject;
        try {
            subject = UUID.fromString(requester);
        } catch (IllegalArgumentException notAReference) {
            return null;
        }
        Map<String, Object> question = new LinkedHashMap<>();
        question.put("scopeKind", scopeKind);
        question.put("tenantId", tenantId);
        question.put("bookId", bookId);
        question.put("subject", subject);
        question.put("permissions", List.of(permission));
        return post("/standing-authority", question, Standing.class);
    }

    private <T> T post(String path, Object body, Class<T> type) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            return null;
        }
        try {
            return client.post()
                    .uri(BASE + path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(type);
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The identity service did not answer: {}",
                    unavailable.getClass().getSimpleName());
            return null;
        }
    }
}
