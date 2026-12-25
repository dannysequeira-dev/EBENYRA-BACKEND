package com.ebenyra.marketpublication.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** @param maxAuthorityAge how long a statement of an owner counts, at most five minutes */
@ConfigurationProperties("ebenyra.publication")
public record PublicationProperties(Duration maxAuthorityAge, Owner events, Owner prices, Owner markets) {

    public record Owner(URI url, String token) {}

    public PublicationProperties {
        if (maxAuthorityAge == null
                || !maxAuthorityAge.isPositive()
                || maxAuthorityAge.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalStateException("The authority age is between 0 and 5 minutes");
        }
    }
}
