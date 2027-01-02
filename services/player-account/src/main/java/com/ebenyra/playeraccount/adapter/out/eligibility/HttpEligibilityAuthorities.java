package com.ebenyra.playeraccount.adapter.out.eligibility;

import com.ebenyra.playeraccount.application.port.EligibilityAuthorities;
import com.ebenyra.playeraccount.domain.Eligibility;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/**
 * S04, S05 and S18 by HTTP, when an address is configured; none of them exists yet. One that is not configured, does not
 * answer or answers something unreadable is UNAVAILABLE.
 */
public final class HttpEligibilityAuthorities implements EligibilityAuthorities {

    private static final List<String> AUTHORITIES = List.of("S04", "S05", "S18");

    private record Reply(Eligibility.Outcome outcome, String code, String version, String validUntil) {}

    private final Map<String, RestClient> clients = new LinkedHashMap<>();

    /** @param urls addresses by authority; a missing or blank one is not configured */
    public HttpEligibilityAuthorities(Map<String, String> urls) {
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(2));
        urls.forEach((authority, url) -> {
            if (url != null && !url.isBlank()) {
                clients.put(
                        authority,
                        RestClient.builder()
                                .baseUrl(url)
                                .requestFactory(factory)
                                .build());
            }
        });
    }

    @Override
    public List<Eligibility.Check> ask(UUID tenantId, UUID bookId, UUID accountId, UUID subjectId, String operation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        Map<String, Object> question = new LinkedHashMap<>();
        question.put("tenantId", tenantId);
        question.put("bookId", bookId);
        question.put("accountId", accountId);
        question.put("subjectId", subjectId);
        question.put("operation", operation);
        List<Eligibility.Check> checks = new ArrayList<>();
        for (String authority : AUTHORITIES) {
            checks.add(ask(authority, question));
        }
        return checks;
    }

    private Eligibility.Check ask(String authority, Map<String, Object> question) {
        RestClient client = clients.get(authority);
        if (client == null) {
            return unavailable(authority, Eligibility.NOT_MATERIALIZED);
        }
        try {
            Reply reply = client.post()
                    .uri("/internal/v1/eligibility")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(question)
                    .retrieve()
                    .body(Reply.class);
            return reply == null || reply.outcome() == null
                    ? unavailable(authority, "NO_ANSWER")
                    : new Eligibility.Check(
                            authority, reply.outcome(), reply.code(), reply.version(), reply.validUntil());
        } catch (RuntimeException silent) {
            return unavailable(authority, "NO_ANSWER");
        }
    }

    private static Eligibility.Check unavailable(String authority, String code) {
        return new Eligibility.Check(authority, Eligibility.Outcome.UNAVAILABLE, code, null, null);
    }
}
