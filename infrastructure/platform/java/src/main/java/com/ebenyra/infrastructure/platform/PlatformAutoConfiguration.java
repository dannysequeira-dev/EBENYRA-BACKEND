package com.ebenyra.infrastructure.platform;

import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

/** Wires the cross-cutting behaviour every service shares. */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
            "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"
        })
@EnableConfigurationProperties({ServiceAuthProperties.class, TransportProperties.class})
@Import(ApiExceptionHandler.class)
public class PlatformAutoConfiguration {

    @Bean
    FilterRegistrationBean<CorrelationFilter> correlationFilter() {
        FilterRegistrationBean<CorrelationFilter> bean = new FilterRegistrationBean<>(new CorrelationFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }

    @Bean
    FilterRegistrationBean<ServiceAuthFilter> serviceAuthFilter(
            ServiceAuthProperties properties, ObjectProvider<SelfAuthenticatedPath> selfAuthenticated) {
        FilterRegistrationBean<ServiceAuthFilter> bean = new FilterRegistrationBean<>(new ServiceAuthFilter(
                properties,
                selfAuthenticated.stream().map(SelfAuthenticatedPath::path).collect(Collectors.toUnmodifiableSet())));
        // After correlation and observation, before any handler.
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return bean;
    }

    @Bean
    TransportPolicy transportPolicy(
            TransportProperties properties, Environment environment, ObjectProvider<SslBundles> bundles) {
        return new TransportPolicy(properties, environment, bundles.getIfAvailable());
    }

    @Bean
    StrictJsonCustomizer strictJsonCustomizer() {
        return new StrictJsonCustomizer();
    }
}
