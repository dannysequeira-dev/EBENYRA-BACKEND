package com.ebenyra.identity.adapter.out.accounts;

import com.ebenyra.identity.application.port.PlayerAccounts;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/** S03 by HTTP with the token of S02. Without an address or an answer the account is UNAVAILABLE, never guessed. */
public final class HttpPlayerAccounts implements PlayerAccounts {

    private static final Logger LOG = LoggerFactory.getLogger(HttpPlayerAccounts.class);
    private static final Lookup UNAVAILABLE = new Lookup(Status.UNAVAILABLE, null);

    private record Answer(UUID accountId) {}

    private final RestClient client;

    public HttpPlayerAccounts(String url, String token) {
        if (url == null || url.isBlank()) {
            this.client = null;
            return;
        }
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(2));
        this.client = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(url)
                .defaultHeader("Authorization", "Bearer " + token)
                .build();
    }

    @Override
    public Lookup account(UUID tenantId, UUID bookId, UUID subjectId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            return UNAVAILABLE;
        }
        try {
            Answer answer = client.get()
                    .uri(
                            "/internal/v1/player-accounts/lookup?tenantId={tenant}&bookId={book}&subjectId={subject}",
                            tenantId,
                            bookId,
                            subjectId)
                    .retrieve()
                    .body(Answer.class);
            if (answer == null) {
                return UNAVAILABLE;
            }
            return answer.accountId() == null
                    ? new Lookup(Status.NONE, null)
                    : new Lookup(Status.FOUND, answer.accountId());
        } catch (RuntimeException silent) {
            LOG.warn("The player accounts did not answer: {}", silent.getClass().getSimpleName());
            return UNAVAILABLE;
        }
    }
}
