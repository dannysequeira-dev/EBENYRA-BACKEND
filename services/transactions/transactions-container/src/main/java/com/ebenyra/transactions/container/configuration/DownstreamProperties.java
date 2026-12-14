package com.ebenyra.transactions.container.configuration;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.downstream")
public record DownstreamProperties(
        URI walletUrl,
        String walletToken,
        URI ledgerUrl,
        String ledgerToken,
        Duration connectTimeout,
        Duration readTimeout) {

    /** Credentials must never reach logs. */
    @Override
    public String toString() {
        return "DownstreamProperties[walletUrl=" + walletUrl + ", ledgerUrl=" + ledgerUrl + "]";
    }
}
