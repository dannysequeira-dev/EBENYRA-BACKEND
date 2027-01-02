package com.ebenyra.tradingoperations.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Standing authority at the identity owner.
 *
 * @param authorsWithoutPerson whether work that no person is responsible for keeps the check of its configured author
 */
@ConfigurationProperties("ebenyra.standing")
public record StandingProperties(
        URI url, String token, @DefaultValue("true") boolean authorsWithoutPerson) {}
