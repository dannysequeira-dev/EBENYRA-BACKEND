package com.ebenyra.tradingoperations.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The pricing owner and this service's own credential for it. */
@ConfigurationProperties("ebenyra.pricing")
public record TradingProperties(URI url, String token) {}
