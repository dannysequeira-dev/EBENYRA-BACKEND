package com.ebenyra.marketcatalog.container.configuration;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ebenyra.events")
public record EventsProperties(URI url, String token, Duration connectTimeout, Duration readTimeout) {}
