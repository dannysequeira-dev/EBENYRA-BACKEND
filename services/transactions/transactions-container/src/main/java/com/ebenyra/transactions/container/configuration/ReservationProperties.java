package com.ebenyra.transactions.container.configuration;

import com.ebenyra.transactions.domain.core.valueobjects.Product;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Reservation expiry. No time-to-live is approved (ADR-010), so none is configured by default and no
 * reservation expires: funds stay held until the owner decides.
 *
 * @param expiry time-to-live per product. A cashier withdrawal can never be configured: its external
 *     payment may still be in flight, and releasing the funds could pay them out twice
 */
@ConfigurationProperties("ebenyra.reservations")
public record ReservationProperties(Map<Product, Duration> expiry, int expiryBatchSize) {

    public ReservationProperties {
        expiry = expiry == null ? Map.of() : Map.copyOf(expiry);
        expiry.forEach((product, timeToLive) -> {
            if (product != Product.CASINO) {
                throw new IllegalStateException("Reservation expiry cannot be enabled for " + product);
            }
            if (timeToLive == null || !timeToLive.isPositive()) {
                throw new IllegalStateException("A reservation time-to-live must be positive");
            }
        });
        if (expiryBatchSize < 1) {
            throw new IllegalStateException("ebenyra.reservations.expiry-batch-size must be positive");
        }
    }
}
