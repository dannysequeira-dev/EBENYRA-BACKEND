package com.ebenyra.reconciliation.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Technical settings of a run. They bound load; none of them is an approved threshold (ADR-010).
 *
 * @param parallelism wallets checked at the same time
 * @param attempts readings of a wallet that keeps changing before it is reported inconclusive
 * @param retryDelay pause before the next reading, multiplied by the attempt number
 * @param pageSize rows per source request
 */
@ConfigurationProperties("ebenyra.reconciliation")
public record ReconciliationProperties(int parallelism, int attempts, Duration retryDelay, int pageSize) {

    public ReconciliationProperties {
        if (parallelism < 1 || parallelism > 64 || attempts < 1 || attempts > 20) {
            throw new IllegalStateException("Reconciliation parallelism or attempts are out of range");
        }
        if (retryDelay == null || retryDelay.isNegative()) {
            throw new IllegalStateException("A non-negative retry delay is required");
        }
        if (pageSize < 1 || pageSize > 500) {
            throw new IllegalStateException("The page size must be between 1 and 500");
        }
    }
}
