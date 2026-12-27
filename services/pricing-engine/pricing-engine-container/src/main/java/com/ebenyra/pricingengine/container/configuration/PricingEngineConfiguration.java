package com.ebenyra.pricingengine.container.configuration;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.pricingengine.application.rest.controllers.PricingController;
import com.ebenyra.pricingengine.dataaccess.outbox.OutboxPriceFacts;
import com.ebenyra.pricingengine.dataaccess.price.adapters.JdbcPolicyRepository;
import com.ebenyra.pricingengine.dataaccess.price.adapters.JdbcPriceRepository;
import com.ebenyra.pricingengine.domain.service.policies.PricingPermissions;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PolicyRepository;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PriceRepository;
import com.ebenyra.pricingengine.domain.service.ports.input.service.PolicyService;
import com.ebenyra.pricingengine.domain.service.ports.input.service.PricingService;
import com.ebenyra.pricingengine.domain.service.ports.output.Fixtures;
import com.ebenyra.pricingengine.domain.service.ports.output.MarketDefinitions;
import com.ebenyra.pricingengine.domain.service.ports.output.ModelSnapshots;
import com.ebenyra.pricingengine.domain.service.ports.output.message.PriceFacts;
import com.ebenyra.pricingengine.domain.service.services.PolicyServiceImpl;
import com.ebenyra.pricingengine.domain.service.services.PricingServiceImpl;
import com.ebenyra.pricingengine.integration.http.HttpOwnerReads;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S12. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({MarketsProperties.class, ModelsProperties.class, EventsProperties.class})
public class PricingEngineConfiguration {

    /** A grant for prices without explicit scopes stops the service. */
    @Bean
    InitializingBean pricingCallerPolicy(ServiceAuthProperties callers) {
        return () -> CallerPolicy.requireExplicitScopes(
                callers, Set.of(PricingPermissions.READ, PricingPermissions.CALCULATE, PricingPermissions.POLICY));
    }

    @Bean
    PriceRepository priceRepository(JdbcClient jdbc, JsonMapper json) {
        return new JdbcPriceRepository(jdbc, json);
    }

    @Bean
    PolicyRepository policyRepository(JdbcClient jdbc, JsonMapper json) {
        return new JdbcPolicyRepository(jdbc, json);
    }

    @Bean
    PriceFacts priceFacts(OutboxWriter outbox) {
        return new OutboxPriceFacts(outbox);
    }

    /** One adapter for the owners: it is the MarketDefinitions, the ModelSnapshots and the Fixtures. */
    @Bean
    HttpOwnerReads ownerReads(
            MarketsProperties markets,
            ModelsProperties models,
            EventsProperties events,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        return new HttpOwnerReads(
                new HttpOwnerReads.Owner(
                        markets.url(), markets.token(), markets.connectTimeout(), markets.readTimeout()),
                new HttpOwnerReads.Owner(models.url(), models.token(), models.connectTimeout(), models.readTimeout()),
                new HttpOwnerReads.Owner(events.url(), events.token(), events.connectTimeout(), events.readTimeout()),
                builder,
                json,
                transport);
    }

    @Bean
    PricingService pricingService(
            PriceRepository prices,
            PolicyRepository policies,
            MarketDefinitions markets,
            ModelSnapshots models,
            Fixtures fixtures,
            PriceFacts facts,
            UnitOfWork transaction) {
        return new PricingServiceImpl(
                prices, policies, markets, models, fixtures, facts, transaction, Clock.systemUTC());
    }

    @Bean
    PolicyService policyService(PolicyRepository policies, PriceFacts facts, UnitOfWork transaction) {
        return new PolicyServiceImpl(policies, facts, transaction);
    }

    @Bean
    PricingController pricingController(PricingService prices, PolicyService policies) {
        return new PricingController(prices, policies);
    }
}
