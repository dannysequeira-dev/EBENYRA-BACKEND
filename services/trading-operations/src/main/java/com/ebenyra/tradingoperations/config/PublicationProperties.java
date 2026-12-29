package com.ebenyra.tradingoperations.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The publication owner and this service's own credential for it. */
@ConfigurationProperties("ebenyra.publication")
public record PublicationProperties(URI url, String token) {}
