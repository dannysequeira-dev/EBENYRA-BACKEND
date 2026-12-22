package com.ebenyra.infrastructure.platform;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param insecureAllowed permits plain HTTP, inbound and outbound. Only for isolated local sandboxes;
 *     it defaults to false, so an unconfigured service refuses to start without TLS
 * @param clientBundle name of the Spring SSL bundle used for outbound calls; it supplies the trust
 *     material and, for mutual TLS, the client certificate
 */
@ConfigurationProperties("ebenyra.transport")
public record TransportProperties(boolean insecureAllowed, String clientBundle) {}
