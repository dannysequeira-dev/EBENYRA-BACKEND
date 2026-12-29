package com.ebenyra.marketpublication.config;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.dataaccess.CommandReceipts;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketpublication.adapter.out.http.HttpFixtures;
import com.ebenyra.marketpublication.adapter.out.http.HttpMarkets;
import com.ebenyra.marketpublication.adapter.out.http.HttpPrices;
import com.ebenyra.marketpublication.adapter.out.outbox.OutboxBoardFacts;
import com.ebenyra.marketpublication.application.AuthorityService;
import com.ebenyra.marketpublication.application.BoardService;
import com.ebenyra.marketpublication.application.InvalidationService;
import com.ebenyra.marketpublication.application.MarketFactService;
import com.ebenyra.marketpublication.application.OfferService;
import com.ebenyra.marketpublication.application.OwnerFactService;
import com.ebenyra.marketpublication.application.PriceFactService;
import com.ebenyra.marketpublication.application.PublicationService;
import com.ebenyra.marketpublication.application.ReconciliationService;
import com.ebenyra.marketpublication.application.SnapshotService;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Deliveries;
import com.ebenyra.marketpublication.application.port.FeedPosition;
import com.ebenyra.marketpublication.application.port.Fixtures;
import com.ebenyra.marketpublication.application.port.Markets;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.application.port.Prices;
import java.time.Clock;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S14. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(PublicationProperties.class)
public class MarketPublicationConfiguration {

    @Bean
    IdempotentCommands idempotentCommands(JdbcClient jdbc, JsonMapper json) {
        return new CommandReceipts(jdbc, json);
    }

    @Bean
    Fixtures fixtures(
            PublicationProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpFixtures(properties.events().url(), properties.events().token(), builder, json, transport);
    }

    @Bean
    BoardFacts boardFacts(OutboxWriter outbox, PublicationProperties properties) {
        return new OutboxBoardFacts(outbox, properties.maxAuthorityAge());
    }

    @Bean
    BoardService boardService(
            BoardStore store,
            BoardFacts facts,
            Fixtures fixtures,
            IdempotentCommands commands,
            UnitOfWork transaction,
            PublicationProperties properties,
            ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(
                callers, Set.of("board:read", "board:write", "publications:write", "invalidations:write"));
        return new BoardService(
                store, facts, fixtures, commands, transaction, Clock.systemUTC(), properties.maxAuthorityAge());
    }

    @Bean
    AuthorityService authorityService(
            BoardStore store,
            BoardFacts facts,
            Fixtures fixtures,
            UnitOfWork transaction,
            PublicationProperties properties) {
        return new AuthorityService(
                store, facts, fixtures, transaction, Clock.systemUTC(), properties.maxAuthorityAge());
    }

    @Bean
    SnapshotService snapshotService(
            BoardStore boards, OfferStore offers, UnitOfWork transaction, PublicationProperties properties) {
        return new SnapshotService(boards, offers, transaction, Clock.systemUTC(), properties.maxAuthorityAge());
    }

    @Bean
    Prices prices(
            PublicationProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpPrices(properties.prices().url(), properties.prices().token(), builder, json, transport);
    }

    @Bean
    Markets markets(
            PublicationProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpMarkets(properties.markets().url(), properties.markets().token(), builder, json, transport);
    }

    @Bean
    PublicationService publicationService(
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Prices prices,
            Markets markets,
            Fixtures fixtures,
            IdempotentCommands commands,
            UnitOfWork transaction,
            PublicationProperties properties) {
        return new PublicationService(
                offers,
                boards,
                facts,
                prices,
                markets,
                fixtures,
                commands,
                transaction,
                Clock.systemUTC(),
                properties.maxAuthorityAge());
    }

    @Bean
    OfferService offerService(
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Prices prices,
            Markets markets,
            IdempotentCommands commands,
            UnitOfWork transaction,
            PublicationProperties properties) {
        return new OfferService(
                offers,
                boards,
                facts,
                prices,
                markets,
                commands,
                transaction,
                Clock.systemUTC(),
                properties.maxAuthorityAge());
    }

    @Bean
    OwnerFactService ownerFactService(
            Deliveries deliveries, BoardStore boards, BoardFacts facts, UnitOfWork transaction) {
        return new OwnerFactService(deliveries, boards, facts, transaction);
    }

    @Bean
    ReconciliationService reconciliationService(AuthorityService authority, FeedPosition feed, UnitOfWork transaction) {
        return new ReconciliationService(authority, feed, transaction);
    }

    @Bean
    MarketFactService marketFactService(
            Deliveries deliveries,
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Markets markets,
            UnitOfWork transaction) {
        return new MarketFactService(deliveries, offers, boards, facts, markets, transaction);
    }

    @Bean
    PriceFactService priceFactService(
            Deliveries deliveries,
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Prices prices,
            UnitOfWork transaction) {
        return new PriceFactService(deliveries, offers, boards, facts, prices, transaction);
    }

    @Bean
    InvalidationService invalidationService(
            OfferStore offers, BoardStore boards, BoardFacts facts, UnitOfWork transaction) {
        return new InvalidationService(offers, boards, facts, transaction);
    }
}
