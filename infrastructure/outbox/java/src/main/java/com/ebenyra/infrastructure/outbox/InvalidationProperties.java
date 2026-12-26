package com.ebenyra.infrastructure.outbox;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where an owner tells the publication service that offers depending on it have to come down. */
@ConfigurationProperties("ebenyra.invalidation")
public record InvalidationProperties(URI url, String token, List<String> types, Duration delay) {

    public InvalidationProperties {
        types = types == null ? List.of() : List.copyOf(types);
        delay = delay == null ? Duration.ofSeconds(1) : delay;
    }
}
