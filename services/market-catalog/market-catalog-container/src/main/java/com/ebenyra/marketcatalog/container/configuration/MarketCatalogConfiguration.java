package com.ebenyra.marketcatalog.container.configuration;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketcatalog.application.rest.controllers.DefinitionController;
import com.ebenyra.marketcatalog.application.rest.controllers.MarketController;
import com.ebenyra.marketcatalog.dataaccess.market.adapters.JdbcMarketReceipts;
import com.ebenyra.marketcatalog.dataaccess.market.adapters.JpaDefinitionRepository;
import com.ebenyra.marketcatalog.dataaccess.market.adapters.JpaMarketRepository;
import com.ebenyra.marketcatalog.dataaccess.market.mappers.StoredMapper;
import com.ebenyra.marketcatalog.dataaccess.outbox.JdbcMarketFacts;
import com.ebenyra.marketcatalog.domain.service.policies.MarketPermissions;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.DefinitionRepository;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketReceipts;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketRepository;
import com.ebenyra.marketcatalog.domain.service.ports.input.service.DefinitionService;
import com.ebenyra.marketcatalog.domain.service.ports.input.service.MarketService;
import com.ebenyra.marketcatalog.domain.service.ports.output.CatalogSports;
import com.ebenyra.marketcatalog.domain.service.ports.output.Fixtures;
import com.ebenyra.marketcatalog.domain.service.ports.output.message.MarketFacts;
import com.ebenyra.marketcatalog.domain.service.services.DefinitionServiceImpl;
import com.ebenyra.marketcatalog.domain.service.services.MarketServiceImpl;
import com.ebenyra.marketcatalog.integration.http.HttpOwnerReads;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S10. */
@Configuration(proxyBeanMethods = false)
@EntityScan("com.ebenyra.marketcatalog.dataaccess")
@EnableConfigurationProperties({CatalogProperties.class, EventsProperties.class})
public class MarketCatalogConfiguration {

    /** A grant for markets without explicit scopes stops the service. */
    @Bean
    InitializingBean marketCallerPolicy(ServiceAuthProperties callers) {
        return () -> CallerPolicy.requireExplicitScopes(
                callers, Set.of(MarketPermissions.READ, MarketPermissions.CREATE, MarketPermissions.WRITE));
    }

    @Bean
    StoredMapper storedMapper(JsonMapper json) {
        return new StoredMapper(json);
    }

    @Bean
    DefinitionRepository definitionRepository(EntityManagerFactory factory, JdbcClient jdbc, StoredMapper mapper) {
        return new JpaDefinitionRepository(factory, jdbc, mapper);
    }

    @Bean
    MarketRepository marketRepository(EntityManagerFactory factory, StoredMapper mapper) {
        return new JpaMarketRepository(factory, mapper);
    }

    @Bean
    MarketReceipts marketReceipts(JdbcClient jdbc, StoredMapper mapper) {
        return new JdbcMarketReceipts(jdbc, mapper);
    }

    @Bean
    MarketFacts marketFacts(JdbcClient jdbc, JsonMapper json) {
        return new JdbcMarketFacts(jdbc, json);
    }

    /** One adapter for both owners: it is the CatalogSports and the Fixtures of the use cases. */
    @Bean
    HttpOwnerReads ownerReads(
            CatalogProperties catalog,
            EventsProperties events,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        return new HttpOwnerReads(
                new HttpOwnerReads.Owner(
                        catalog.url(), catalog.token(), catalog.connectTimeout(), catalog.readTimeout()),
                new HttpOwnerReads.Owner(events.url(), events.token(), events.connectTimeout(), events.readTimeout()),
                builder,
                json,
                transport);
    }

    @Bean
    DefinitionService definitionService(
            DefinitionRepository definitions,
            MarketReceipts receipts,
            MarketFacts facts,
            CatalogSports catalog,
            UnitOfWork transaction) {
        return new DefinitionServiceImpl(definitions, receipts, facts, catalog, transaction, Clock.systemUTC());
    }

    @Bean
    MarketService marketService(
            MarketRepository markets,
            DefinitionRepository definitions,
            MarketReceipts receipts,
            MarketFacts facts,
            CatalogSports catalog,
            Fixtures fixtures,
            UnitOfWork transaction) {
        return new MarketServiceImpl(
                markets, definitions, receipts, facts, catalog, fixtures, transaction, Clock.systemUTC());
    }

    @Bean
    DefinitionController definitionController(DefinitionService definitions) {
        return new DefinitionController(definitions);
    }

    @Bean
    MarketController marketController(MarketService markets) {
        return new MarketController(markets);
    }
}
