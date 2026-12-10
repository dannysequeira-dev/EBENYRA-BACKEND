package com.ebenyra.platform;

import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.UnitOfWork;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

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
    FilterRegistrationBean<ServiceAuthFilter> serviceAuthFilter(ServiceAuthProperties properties) {
        FilterRegistrationBean<ServiceAuthFilter> bean =
                new FilterRegistrationBean<>(new ServiceAuthFilter(properties));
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
    UnitOfWork unitOfWork(PlatformTransactionManager transactionManager, ObjectProvider<AdmissionGate> gate) {
        // A service that wires the fence has a gate. There is no setting that removes it.
        return new SpringUnitOfWork(transactionManager, gate.getIfAvailable());
    }

    @Bean
    StrictJsonCustomizer strictJsonCustomizer() {
        return new StrictJsonCustomizer();
    }

    @Bean
    Outbox outbox(JdbcClient jdbc, JsonMapper json, @Value("${spring.application.name}") String producer) {
        return new Outbox(jdbc, json, producer);
    }
}
