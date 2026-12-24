package com.ebenyra.eventlifecycle.container.configuration;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.eventlifecycle.application.rest.controllers.EventController;
import com.ebenyra.eventlifecycle.dataaccess.event.adapters.JdbcEventReceipts;
import com.ebenyra.eventlifecycle.dataaccess.event.adapters.JdbcFixtureRepository;
import com.ebenyra.eventlifecycle.dataaccess.outbox.JdbcLifecycleFacts;
import com.ebenyra.eventlifecycle.domain.service.policies.EventPermissions;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.EventReceipts;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.FixtureRepository;
import com.ebenyra.eventlifecycle.domain.service.ports.input.service.EventCommandService;
import com.ebenyra.eventlifecycle.domain.service.ports.input.service.EventQueryService;
import com.ebenyra.eventlifecycle.domain.service.ports.output.CatalogReferences;
import com.ebenyra.eventlifecycle.domain.service.ports.output.message.LifecycleFacts;
import com.ebenyra.eventlifecycle.domain.service.services.EventCommandServiceImpl;
import com.ebenyra.eventlifecycle.domain.service.services.EventQueryServiceImpl;
import com.ebenyra.eventlifecycle.integration.http.HttpCatalogReferences;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S07. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CatalogProperties.class)
public class EventLifecycleConfiguration {

    /** A grant for events without explicit scopes stops the service. */
    @Bean
    InitializingBean eventCallerPolicy(ServiceAuthProperties callers) {
        return () -> CallerPolicy.requireExplicitScopes(callers, Set.of(EventPermissions.READ, EventPermissions.WRITE));
    }

    @Bean
    FixtureRepository fixtureRepository(JdbcClient jdbc, JsonMapper json) {
        return new JdbcFixtureRepository(jdbc, json);
    }

    @Bean
    EventReceipts eventReceipts(JdbcClient jdbc, JsonMapper json) {
        return new JdbcEventReceipts(jdbc, json);
    }

    @Bean
    LifecycleFacts lifecycleFacts(JdbcClient jdbc, JsonMapper json) {
        return new JdbcLifecycleFacts(jdbc, json);
    }

    @Bean
    CatalogReferences catalogReferences(
            CatalogProperties catalog, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpCatalogReferences(
                catalog.url(),
                catalog.token(),
                catalog.connectTimeout(),
                catalog.readTimeout(),
                builder,
                json,
                transport);
    }

    @Bean
    EventCommandService eventCommandService(
            FixtureRepository fixtures,
            EventReceipts receipts,
            LifecycleFacts facts,
            CatalogReferences catalog,
            UnitOfWork transaction) {
        return new EventCommandServiceImpl(fixtures, receipts, facts, catalog, transaction, Clock.systemUTC());
    }

    @Bean
    EventQueryService eventQueryService(FixtureRepository fixtures, UnitOfWork transaction) {
        return new EventQueryServiceImpl(fixtures, transaction);
    }

    @Bean
    EventController eventController(EventCommandService commands, EventQueryService queries) {
        return new EventController(commands, queries);
    }
}
