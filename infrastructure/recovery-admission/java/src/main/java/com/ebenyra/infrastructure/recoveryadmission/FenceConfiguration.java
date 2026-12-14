package com.ebenyra.infrastructure.recoveryadmission;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * What a service that holds financial state imports into its composition root. There is no setting
 * that disables it: a service without the configuration it needs does not start.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({FenceProperties.class, GateDatabaseProperties.class})
public class FenceConfiguration {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Bean
    JdbcGateView gateView(JdbcClient jdbc) {
        return new JdbcGateView(jdbc);
    }

    @Bean
    FenceMonitor fenceMonitor(FenceProperties properties, JdbcGateView gate, TransportPolicy transport) {
        return new FenceMonitor(
                properties,
                new HttpFenceLeaseClient(properties, transport),
                gate,
                System::nanoTime,
                () -> HexFormat.of().formatHex(randomBytes()));
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    @Bean
    FenceMetrics fenceMetrics(FenceMonitor monitor) {
        return new FenceMetrics(monitor);
    }

    @Bean
    AdmissionGate admissionGate(JdbcClient jdbc, FenceMonitor monitor) {
        return new JdbcAdmissionGate(jdbc, monitor);
    }

    /** The pool of the gate role. It is closed with the context, and it is not a data source bean. */
    @Bean
    GateDatabase gateDatabase(GateDatabaseProperties properties) {
        return GateDatabase.open(properties);
    }

    @Bean
    FenceCoordinator fenceCoordinator(
            FenceMonitor monitor, GateDatabase gate, JdbcClient runtime, FenceProperties properties) {
        return gate.coordinator(monitor, properties, runtime);
    }
}
