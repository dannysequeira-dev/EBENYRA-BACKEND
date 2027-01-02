package com.ebenyra.identity.adapter.out.directory;

import com.ebenyra.identity.application.port.SubjectSecuritySource;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/** Reads what a witness of S02, which is S01 or S03, holds, with the credential of S02. */
public final class HttpSubjectSecuritySource implements SubjectSecuritySource {

    private final RestClient client;
    private final String path;

    public HttpSubjectSecuritySource(String url, String token, String path) {
        this.path = path;
        if (url == null || url.isBlank()) {
            this.client = null;
            return;
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(url)
                .defaultHeader("Authorization", "Bearer " + token)
                .build();
    }

    @Override
    public Page read(UUID after) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            throw new IllegalStateException("No import source is configured");
        }
        Page page = client.get()
                .uri(path + (after == null ? "" : "?after=" + after))
                .retrieve()
                .body(Page.class);
        if (page == null) {
            throw new IllegalStateException("A witness answered nothing");
        }
        return page;
    }
}
