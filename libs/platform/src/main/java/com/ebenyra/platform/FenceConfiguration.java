package com.ebenyra.platform;

import com.ebenyra.platform.core.AdmissionGate;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * What a service that holds financial state imports into its composition root. There is no setting
 * that disables it: a service without the configuration it needs does not start.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FenceProperties.class)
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

    @Bean
    FenceCoordinator fenceCoordinator(
            FenceMonitor monitor, JdbcClient jdbc, PlatformTransactionManager manager, FenceProperties properties) {
        return new FenceCoordinator(monitor, jdbc, manager, properties);
    }
}
