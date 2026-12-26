package com.ebenyra.infrastructure.outbox;

import com.ebenyra.infrastructure.platform.TransportPolicy;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Nothing here runs unless an owner is told where the publication service is. */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
            "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
            "com.ebenyra.infrastructure.platform.PlatformAutoConfiguration"
        })
@ConditionalOnProperty("ebenyra.invalidation.url")
@EnableConfigurationProperties(InvalidationProperties.class)
public class InvalidationAutoConfiguration {

    @Bean
    InvalidationLoop invalidationLoop(
            InvalidationProperties properties, TransportPolicy transport, JdbcClient jdbc, JsonMapper json) {
        var sink = new HttpInvalidationSink(properties, transport, json);
        return new InvalidationLoop(
                OutboxRelay.invalidations(jdbc, json, sink, properties.types()), sink, properties.delay());
    }
}
