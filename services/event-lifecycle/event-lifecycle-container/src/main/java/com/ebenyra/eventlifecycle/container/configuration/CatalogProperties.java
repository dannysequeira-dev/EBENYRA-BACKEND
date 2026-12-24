package com.ebenyra.eventlifecycle.container.configuration;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.catalog")
public record CatalogProperties(URI url, String token, Duration connectTimeout, Duration readTimeout) {}
