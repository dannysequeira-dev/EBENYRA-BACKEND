package com.ebenyra.reconciliation.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.sources")
public record SourceProperties(
        URI walletUrl,
        URI ledgerUrl,
        URI transactionsUrl,
        String walletToken,
        String walletFreezeToken,
        String ledgerToken,
        String transactionsToken,
        Duration connectTimeout,
        Duration readTimeout) {

    /** The credential must never reach logs. */
    @Override
    public String toString() {
        return "SourceProperties[walletUrl=" + walletUrl + ", ledgerUrl=" + ledgerUrl + ", transactionsUrl="
                + transactionsUrl + "]";
    }
}
