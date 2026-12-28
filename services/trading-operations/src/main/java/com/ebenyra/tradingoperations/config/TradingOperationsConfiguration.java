package com.ebenyra.tradingoperations.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.tradingoperations.adapter.out.http.HttpFollowReads;
import com.ebenyra.tradingoperations.adapter.out.http.HttpMarketDefinitions;
import com.ebenyra.tradingoperations.adapter.out.http.HttpPricing;
import com.ebenyra.tradingoperations.adapter.out.http.HttpPublications;
import com.ebenyra.tradingoperations.application.FamilyExpansion;
import com.ebenyra.tradingoperations.application.FamilyRecalculationService;
import com.ebenyra.tradingoperations.application.FamilyService;
import com.ebenyra.tradingoperations.application.FollowGuard;
import com.ebenyra.tradingoperations.application.FollowRuleService;
import com.ebenyra.tradingoperations.application.FollowService;
import com.ebenyra.tradingoperations.application.InstructionService;
import com.ebenyra.tradingoperations.application.LineProfileService;
import com.ebenyra.tradingoperations.application.LockService;
import com.ebenyra.tradingoperations.application.SuspensionService;
import com.ebenyra.tradingoperations.application.port.FamilyMarkets;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowReads;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LinePrices;
import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.application.port.Publications;
import com.ebenyra.tradingoperations.application.port.RecalculationReads;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S13. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({
    TradingProperties.class,
    PublicationProperties.class,
    MarketProperties.class,
    FollowingProperties.class,
    ModelProperties.class
})
public class TradingOperationsConfiguration {

    /**
     * Following, recalculation and resumption each wait on other owners, so they do not share one thread. Stated as a
     * bean because the scheduler that virtual threads bring runs fixed-delay work one task at a time.
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("trading-scheduled-");
        return scheduler;
    }

    @Bean
    HttpPricing pricing(
            TradingProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpPricing(properties.url(), properties.token(), builder, json, transport);
    }

    @Bean
    Publications publications(
            PublicationProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpPublications(properties.url(), properties.token(), builder, json, transport);
    }

    @Bean
    HttpMarketDefinitions marketDefinitions(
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
            ServiceAuthProperties callers,
            FollowGuard guard,
            FamilyExpansion families,
            LineProfileStore profiles) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("trading:instruct", "trading:publish", "trading:read"));
        return new InstructionService(
                store,
                facts,
                pricing,
                publications,
                definitions,
                transaction,
                Clock.systemUTC(),
                guard,
                families,
                profiles);
    }

    @Bean
    SuspensionService suspensionService(SuspensionStore store, InstructionFacts facts, UnitOfWork transaction) {
        return new SuspensionService(store, facts, transaction);
    }

    @Bean
    FollowGuard followGuard(LockStore locks, FollowStore follows, FamilyStore families, ServiceAuthProperties callers) {
        return new FollowGuard(locks, follows, families, (author, scopes) -> authorized(callers, author, scopes));
    }

    /** Whether the author is still a configured caller that may put prices on offer in every scope of the rule. */
    private static boolean authorized(ServiceAuthProperties callers, String author, List<Scope> scopes) {
        var client = callers.callers().get(author);
        return client != null
                && client.permissions().containsAll(Set.of("trading:instruct", "trading:publish"))
                && (client.expiresAt() == null || client.expiresAt().isAfter(Instant.now()))
                && (client.allScopes()
                        || scopes.stream()
                                .allMatch(scope -> client.scopes().stream()
                                        .anyMatch(granted ->
                                                granted.equalsIgnoreCase(scope.tenantId() + "/" + scope.bookId()))));
    }

    @Bean
    LockService lockService(
            LockStore locks,
            InstructionStore instructions,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            FollowingProperties following) {
        return new LockService(
                locks, instructions, definitions, transaction, Clock.systemUTC(), following.longestLock());
    }

    @Bean
    FollowRuleService followRuleService(
            FollowStore follows,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            FollowingProperties following,
            LineProfileStore profiles) {
        return new FollowRuleService(
                follows, definitions, transaction, Clock.systemUTC(), following.longestRule(), profiles);
    }

    @Bean
    FamilyExpansion familyExpansion(
            FamilyStore families,
            MarketDefinitions definitions,
            FamilyMarkets markets,
            LinePrices prices,
            InstructionStore instructions,
            UnitOfWork transaction) {
        return new FamilyExpansion(families, definitions, markets, prices, instructions, transaction);
    }

    @Bean
    FamilyService familyService(
            FamilyStore families, MarketDefinitions definitions, UnitOfWork transaction, LineProfileStore profiles) {
        return new FamilyService(families, definitions, transaction, Clock.systemUTC(), profiles);
    }

    @Bean
    LineProfileService lineProfileService(LineProfileStore profiles, UnitOfWork transaction) {
        return new LineProfileService(profiles, transaction, Clock.systemUTC());
    }

    @Bean
    HttpFollowReads followReads(
            FollowingProperties following,
            TradingProperties pricing,
            PublicationProperties publication,
            ModelProperties models,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport) {
        return new HttpFollowReads(
                new HttpFollowReads.Owner(following.feedUrl(), following.feedToken()),
                new HttpFollowReads.Owner(pricing.url(), pricing.token()),
                new HttpFollowReads.Owner(publication.url(), publication.token()),
                new HttpFollowReads.Owner(models.url(), models.token()),
                builder,
                json,
                transport);
    }

    @Bean
    FollowService followService(
            InstructionService instructions,
            InstructionStore store,
            FollowStore follows,
            FollowGuard guard,
            FollowReads reads,
            MarketDefinitions definitions,
            FamilyMarkets familyMarkets,
            FamilyStore families,
            SuspensionStore suspensions,
            UnitOfWork transaction,
            FollowingProperties following) {
        return new FollowService(
                instructions,
                store,
                follows,
                guard,
                reads,
                definitions,
                familyMarkets,
                families,
                suspensions,
                transaction,
                Clock.systemUTC(),
                following.rulesPerPass());
    }

    @Bean
    FamilyRecalculationService familyRecalculationService(
            InstructionService instructions,
            InstructionStore store,
            FamilyStore families,
            RecalculationReads reads,
            MarketDefinitions definitions,
            SuspensionStore suspensions,
            UnitOfWork transaction,
            FollowGuard guard,
            ServiceAuthProperties callers,
            FollowingProperties following) {
        return new FamilyRecalculationService(
                instructions,
                store,
                families,
                reads,
                definitions,
                suspensions,
                transaction,
                guard,
                Clock.systemUTC(),
                (author, scopes) -> authorized(callers, author, scopes),
                following.rulesPerPass());
    }
}
