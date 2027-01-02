package com.ebenyra.apigateway.config;

import com.ebenyra.apigateway.adapter.in.web.EdgeHandler;
import com.ebenyra.apigateway.adapter.in.web.GatewayRouteSource;
import com.ebenyra.apigateway.adapter.out.http.HttpAuthority;
import com.ebenyra.apigateway.adapter.out.http.HttpUpstreams;
import com.ebenyra.apigateway.application.EdgeExchange;
import com.ebenyra.apigateway.application.EdgeService;
import com.ebenyra.apigateway.application.GatewayService;
import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.infrastructure.edgeauthentication.EdgeAuthenticationConfiguration;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRouteSource;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.platform.TransportProperties;
import java.net.URI;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** The composition root of the API gateway. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GatewayProperties.class)
@Import(EdgeAuthenticationConfiguration.class)
public class GatewayConfiguration {

    @Bean
    Upstreams upstreams(GatewayProperties properties, TransportPolicy transport) {
        return new HttpUpstreams(properties.upstreams(), properties.deadline(), transport);
    }

    @Bean
    GatewayService gatewayService(Upstreams upstreams, GatewayProperties properties, ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of(Routes.PLAYER, Routes.STAFF, Routes.PARTNER));
        return new GatewayService(
                upstreams,
                Clock.systemUTC(),
                new GatewayService.Limits(
                        properties.perSecond(),
                        properties.inFlight(),
                        properties.perCaller(),
                        properties.perUpstream()));
    }

    @Bean
    EdgeRouteSource edgeRoutes(GatewayProperties properties, TransportProperties transport) {
        return new GatewayRouteSource(
                properties.edge().staffHost(),
                properties.edge().partnerHost(),
                transport.insecureAllowed(),
                properties.edge().delegatedGroups());
    }

    @Bean
    EdgeHandler edgeHandler(GatewayService gateway, GatewayProperties properties, TransportPolicy transport) {
        GatewayProperties.Edge edge = properties.edge();
        Map<String, GatewayProperties.Peer> peers = new LinkedHashMap<>();
        peers.put("identity", edge.identity());
        peers.put("tenancy-policy", edge.tenancyPolicy());
        peers.put("player-account", edge.playerAccount());
        peers.put("market-publication", edge.marketPublication());
        peers.put("experience-query", edge.experienceQuery());
        peers.put("trading-operations", edge.tradingOperations());
        Map<String, URI> targets = new LinkedHashMap<>();
        Map<String, String> tokens = new LinkedHashMap<>();
        peers.forEach((name, peer) -> {
            if (peer != null && peer.configured()) {
                targets.put(name, peer.url());
                tokens.put(name, peer.token());
            }
        });
        Upstreams identity = new HttpUpstreams(targets, edge.identityDeadline(), transport);
        var authority = new HttpAuthority(identity, tokens.getOrDefault("identity", ""));
        return new EdgeHandler(new EdgeService(
                gateway,
                new EdgeExchange(authority, System::nanoTime),
                identity,
                new HttpUpstreams(targets, edge.ownerDeadline(), transport),
                tokens,
                new GatewayService.ScopeLimits(
                        edge.perTenant(), edge.perBook(), edge.tenantPerSecond(), edge.bookPerSecond())));
    }
}
