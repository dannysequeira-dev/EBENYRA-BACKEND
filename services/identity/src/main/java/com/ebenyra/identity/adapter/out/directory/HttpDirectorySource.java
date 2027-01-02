package com.ebenyra.identity.adapter.out.directory;

import com.ebenyra.identity.application.port.DirectorySource;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** Reads the directory of S01 with the credential of S02. Unconfigured, it refuses and every book is denied. */
public final class HttpDirectorySource implements DirectorySource {

    private final RestClient client;

    public HttpDirectorySource(String url, String token) {
        if (url == null || url.isBlank()) {
            this.client = null;
            return;
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(2));
        this.client = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(url)
                .defaultHeader("Authorization", "Bearer " + token)
                .build();
    }

    @Override
    public Page read(Long epoch, long after, Long until) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            throw new IllegalStateException("No directory is configured");
        }
        StringBuilder query = new StringBuilder("/internal/v1/tenancy/directory?after=").append(after);
        if (epoch != null) {
            query.append("&epoch=").append(epoch.longValue());
        }
        if (until != null) {
            query.append("&until=").append(until.longValue());
        }
        try {
            return client.get().uri(query.toString()).retrieve().body(Page.class);
        } catch (HttpClientErrorException.Conflict otherEpoch) {
            throw new PositionExpired();
        }
    }
}
