package com.ebenyra.tradingoperations.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The model registry and this service's read-only credential for it. */
@ConfigurationProperties("ebenyra.models")
public record ModelProperties(URI url, String token) {}
