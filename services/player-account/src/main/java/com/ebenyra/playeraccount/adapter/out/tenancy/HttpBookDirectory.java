package com.ebenyra.playeraccount.adapter.out.tenancy;

import com.ebenyra.playeraccount.application.port.BookDirectory;
import com.ebenyra.playeraccount.domain.Book;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * One book of the directory of S01, asked when it is needed (C4 clarification). The record also carries what holds from
 * later instants on; the entry that is due wins. Anything that cannot be read is no permission.
 */
public final class HttpBookDirectory implements BookDirectory {

    private static final String REGISTRATION = "value.access.player-registration";

    private record Change(Map<String, String> record) {}

    private final RestClient client;
    private final Clock clock;

    public HttpBookDirectory(String url, String token, Clock clock) {
        this.clock = clock;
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
    public Optional<Book> book(UUID bookId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            throw new IllegalStateException("No tenancy service is configured");
        }
        Change change;
        try {
            change = client.get()
                    .uri("/internal/v1/tenancy/directory/books/{id}", bookId)
                    .retrieve()
                    .body(Change.class);
        } catch (HttpClientErrorException.NotFound unknown) {
            return Optional.empty();
        }
        if (change == null || change.record() == null) {
            throw new IllegalStateException("The directory answered without a record of the book");
        }
        Map<String, String> record = change.record();
        String realm = record.get("realmId");
        return Optional.of(new Book(
                UUID.fromString(record.get("tenantId")),
                bookId,
                realm == null ? null : UUID.fromString(realm),
                record.get("usableState"),
                Boolean.parseBoolean(record.get("confirmed")),
                Boolean.parseBoolean(registration(record))));
    }

    private String registration(Map<String, String> record) {
        Instant now = clock.instant();
        String value = record.get("policy." + REGISTRATION);
        for (int index = 0; record.containsKey("schedule." + index + ".from"); index++) {
            if (Instant.parse(record.get("schedule." + index + ".from")).isAfter(now)) {
                break;
            }
            value = record.get("schedule." + index + "." + REGISTRATION);
        }
        return value;
    }
}
