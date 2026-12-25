package com.ebenyra.infrastructure.messaging;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param bootstrap the internal listener of the broker; without it nothing of this module runs
 * @param client further client settings, such as the security protocol and the principal of the service
 */
@ConfigurationProperties("ebenyra.broker")
public record BrokerProperties(
        String bootstrap,
        @DefaultValue("500ms") Duration relayDelay,
        @DefaultValue Map<String, String> client) {

    public BrokerProperties {
        client = Map.copyOf(client);
    }

    @Override
    public Map<String, String> client() {
        return Collections.unmodifiableMap(client);
    }

    public static String topic(String producer) {
        return "ebenyra.facts." + producer + ".v1";
    }
}
