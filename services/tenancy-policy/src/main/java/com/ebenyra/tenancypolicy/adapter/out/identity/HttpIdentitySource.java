package com.ebenyra.tenancypolicy.adapter.out.identity;

import com.ebenyra.tenancypolicy.application.port.IdentitySource;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** S02 by HTTP with the token of this workload. */
public final class HttpIdentitySource implements IdentitySource {

    private static final String BASE = "/internal/v1/identity";

    private final RestClient client;

    public HttpIdentitySource(String url, String token) {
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
    public Chain chain(long number) {
        requireNoTransaction();
        return configured()
                .get()
                .uri(BASE + "/security-chain?number=" + number)
                .retrieve()
                .body(Chain.class);
    }

    @Override
    public Facts staffSecurity(Long epoch, long after) {
        requireNoTransaction();
        String query = "?after=" + after + (epoch == null ? "" : "&epoch=" + epoch);
        try {
            return configured()
                    .get()
                    .uri(BASE + "/staff-security-facts" + query)
                    .retrieve()
                    .body(Facts.class);
        } catch (HttpClientErrorException.Conflict otherEpoch) {
            return null;
        }
    }

    @Override
    public Recovery tenantRecovery() {
        requireNoTransaction();
        return configured().get().uri(BASE + "/tenant-recovery").retrieve().body(Recovery.class);
    }

    private RestClient configured() {
        if (client == null) {
            throw new IllegalStateException("No identity service is configured");
        }
        return client;
    }

    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
    }
}
