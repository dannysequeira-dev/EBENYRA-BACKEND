package com.ebenyra.infrastructure.messaging;

import com.ebenyra.infrastructure.outbox.OutboxRelay;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Nothing here runs without a broker address. A service relays only when it says so. */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
            "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"
        })
@ConditionalOnProperty("ebenyra.broker.bootstrap")
@EnableConfigurationProperties(BrokerProperties.class)
public final class MessagingAutoConfiguration {

    /** An unsecured broker is accepted only where unsecured calls are, in a local sandbox. */
    public MessagingAutoConfiguration(
            BrokerProperties broker, @Value("${ebenyra.transport.insecure-allowed:false}") boolean insecureAllowed) {
        String protocol = broker.client().getOrDefault("security.protocol", "PLAINTEXT");
        if (!insecureAllowed && !"SSL".equals(protocol) && !"SASL_SSL".equals(protocol)) {
            throw new IllegalStateException("The broker needs TLS, or ebenyra.transport.insecure-allowed in a sandbox");
        }
    }

    @Bean
    @ConditionalOnProperty(name = "ebenyra.broker.relay", havingValue = "true")
    RelayLoop factRelay(BrokerProperties broker, JdbcClient jdbc, JsonMapper json) {
        KafkaFactSink sink = new KafkaFactSink(broker, json);
        return new RelayLoop(new OutboxRelay(jdbc, json, sink), sink, broker.relayDelay());
    }

    @Bean
    @ConditionalOnBean(FactHandler.class)
    ListenerLoops factListeners(BrokerProperties broker, JsonMapper json, List<FactHandler> handlers, JdbcClient jdbc) {
        return new ListenerLoops(handlers.stream()
                .map(handler ->
                        new ListenerLoop(broker, json, handler, new ConsumerPositions(jdbc), new FactQuarantine(jdbc)))
                .toList());
    }
}
