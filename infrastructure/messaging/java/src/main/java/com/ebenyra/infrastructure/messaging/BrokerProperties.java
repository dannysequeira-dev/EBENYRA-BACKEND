package com.ebenyra.infrastructure.messaging;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param bootstrap the internal listener of the broker; without it nothing of this module runs
 * @param client further client settings, such as the security protocol
 * @param principal the broker login of this service, with its secret; the access lists grant by it
 */
@ConfigurationProperties("ebenyra.broker")
public record BrokerProperties(
        String bootstrap,
        @DefaultValue("500ms") Duration relayDelay,
        @DefaultValue Map<String, String> client,
        String principal,
        String secret) {

    public BrokerProperties {
        client = Map.copyOf(client);
        if (principal != null && !principal.isEmpty()) {
            // The names go into a quoted login statement, so nothing may be able to end the quotes.
            if (!principal.matches("[a-z0-9-]{1,64}") || secret == null || !secret.matches("[A-Za-z0-9_-]{1,128}")) {
                throw new IllegalStateException("The broker login needs a plain principal and secret");
            }
            Map<String, String> login = new HashMap<>(client);
            // Without TLS only where the unsecured transport is allowed; the messaging configuration checks that.
            login.putIfAbsent("security.protocol", "SASL_PLAINTEXT");
            login.put("sasl.mechanism", "PLAIN");
            login.put(
                    "sasl.jaas.config",
                    "org.apache.kafka.common.security.plain.PlainLoginModule required username=\"" + principal
                            + "\" password=\"" + secret + "\";");
            client = Map.copyOf(login);
        }
    }

    @Override
    public Map<String, String> client() {
        return Collections.unmodifiableMap(client);
    }

    /** Leaves the secret and the login statement out. */
    @Override
    public String toString() {
        return "BrokerProperties[bootstrap=" + bootstrap + ", principal=" + principal + "]";
    }

    public static String topic(String producer) {
        return "ebenyra.facts." + producer + ".v1";
    }
}
