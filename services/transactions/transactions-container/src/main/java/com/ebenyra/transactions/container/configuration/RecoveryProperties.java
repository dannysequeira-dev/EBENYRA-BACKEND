package com.ebenyra.transactions.container.configuration;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.recovery")
public record RecoveryProperties(
        boolean enabled,
        Duration interval,
        Duration lease,
        Duration backoffInitial,
        Duration backoffMax,
        int batchSize) {}
