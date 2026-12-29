package com.ebenyra.tradingoperations.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The market owner and this service's read-only credential for it. */
@ConfigurationProperties("ebenyra.markets")
public record MarketProperties(URI url, String token) {}
