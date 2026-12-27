package com.ebenyra.tradingoperations.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.adapter.out.http.HttpMarketDefinitions;
import com.ebenyra.tradingoperations.adapter.out.http.HttpPricing;
import com.ebenyra.tradingoperations.adapter.out.http.HttpPublications;
import com.ebenyra.tradingoperations.application.InstructionService;
import com.ebenyra.tradingoperations.application.SuspensionService;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.application.port.Publications;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import java.time.Clock;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S13. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({TradingProperties.class, PublicationProperties.class, MarketProperties.class})
public class TradingOperationsConfiguration {

    @Bean
    Pricing pricing(
            TradingProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpPricing(properties.url(), properties.token(), builder, json, transport);
    }

    @Bean
    Publications publications(
            PublicationProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpPublications(properties.url(), properties.token(), builder, json, transport);
    }

    @Bean
    MarketDefinitions marketDefinitions(
            MarketProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpMarketDefinitions(properties.url(), properties.token(), builder, json, transport);
    }

    @Bean
    InstructionService instructionService(
            InstructionStore store,
            InstructionFacts facts,
            Pricing pricing,
            Publications publications,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("trading:instruct", "trading:publish", "trading:read"));
        return new InstructionService(store, facts, pricing, publications, definitions, transaction, Clock.systemUTC());
    }

    @Bean
    SuspensionService suspensionService(SuspensionStore store, InstructionFacts facts, UnitOfWork transaction) {
        return new SuspensionService(store, facts, transaction);
    }
}
