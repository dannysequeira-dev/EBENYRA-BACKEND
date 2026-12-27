package com.ebenyra.apigateway.config;

import com.ebenyra.apigateway.adapter.out.http.HttpUpstreams;
import com.ebenyra.apigateway.application.GatewayService;
import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.time.Clock;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The composition root of the API gateway. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GatewayProperties.class)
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
}
