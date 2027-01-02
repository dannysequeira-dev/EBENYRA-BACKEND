package com.ebenyra.marketpublication.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param maxAuthorityAge how long a statement of an owner counts, at most five minutes
 * @param fence the publication fence of F012-02; off unless enabled
 */
@ConfigurationProperties("ebenyra.publication")
public record PublicationProperties(
        Duration maxAuthorityAge, Owner events, Owner prices, Owner markets, Fencing fence) {

    public record Owner(URI url, String token) {}

    /**
     * @param books {@code tenantId/bookId} of the books whose fence is pulled
     * @param exemptBooks books that stay without a fence until their cutover
     */
    public record Fencing(
            boolean enabled, List<String> books, List<String> exemptBooks, long epochFloor, URI url, String token) {
        public Fencing {
            books = books == null ? List.of() : List.copyOf(books);
            exemptBooks = exemptBooks == null ? List.of() : List.copyOf(exemptBooks);
        }

        @Override
        public String toString() {
            return "Fencing[enabled=" + enabled + ", books=" + books.size() + "]";
        }
    }

    public PublicationProperties {
        fence = fence == null ? new Fencing(false, null, null, 1, null, null) : fence;
        if (maxAuthorityAge == null
                || !maxAuthorityAge.isPositive()
                || maxAuthorityAge.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalStateException("The authority age is between 0 and 5 minutes");
        }
    }
}
