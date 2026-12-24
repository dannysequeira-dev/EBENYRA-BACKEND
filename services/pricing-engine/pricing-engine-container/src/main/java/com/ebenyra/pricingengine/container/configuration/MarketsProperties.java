package com.ebenyra.pricingengine.container.configuration;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.markets")
public record MarketsProperties(URI url, String token, Duration connectTimeout, Duration readTimeout) {}
