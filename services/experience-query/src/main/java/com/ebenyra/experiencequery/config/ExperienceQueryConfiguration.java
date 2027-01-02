package com.ebenyra.experiencequery.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.adapter.out.auth.ConfiguredIssuers;
import com.ebenyra.experiencequery.adapter.out.http.HttpBoardSnapshots;
import com.ebenyra.experiencequery.adapter.out.http.HttpCatalogNames;
import com.ebenyra.experiencequery.adapter.out.http.HttpEventCards;
import com.ebenyra.experiencequery.adapter.out.http.HttpTradingFeed;
import com.ebenyra.experiencequery.application.CardService;
import com.ebenyra.experiencequery.application.NavigationService;
import com.ebenyra.experiencequery.application.OfferViews;
import com.ebenyra.experiencequery.application.ProjectionService;
import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.experiencequery.application.RebuildService;
import com.ebenyra.experiencequery.application.SessionService;
import com.ebenyra.experiencequery.application.StreamService;
import com.ebenyra.experiencequery.application.TickerReadService;
import com.ebenyra.experiencequery.application.TickerService;
import com.ebenyra.experiencequery.application.port.BoardSnapshots;
import com.ebenyra.experiencequery.application.port.CardStore;
import com.ebenyra.experiencequery.application.port.CatalogNames;
import com.ebenyra.experiencequery.application.port.Deliveries;
import com.ebenyra.experiencequery.application.port.EventCards;
import com.ebenyra.experiencequery.application.port.FeedPosition;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.application.port.SessionStore;
import com.ebenyra.experiencequery.application.port.StreamStore;
import com.ebenyra.experiencequery.application.port.TickerStore;
import com.ebenyra.experiencequery.application.port.TradingFeed;
import com.ebenyra.experiencequery.domain.MarketGroups;
import com.ebenyra.experiencequery.domain.MarketType;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S35. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ExperienceProperties.class)
@EnableScheduling
public class ExperienceQueryConfiguration {

    /** Every route of a person, for the filter of the delegated context. */
    @Bean
    static BeanFactoryPostProcessor humanRoutes() {
        return factory -> {
            int number = 0;
            for (DelegatedRoute route : HumanRoutes.all()) {
                factory.registerSingleton("humanRoute" + number++, route);
            }
        };
    }

    @Bean
    BoardSnapshots boardSnapshots(
            ExperienceProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpBoardSnapshots(
                properties.board().url(), properties.board().token(), builder, json, transport);
    }

    @Bean
    EventCards eventCards(
            ExperienceProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpEventCards(properties.events().url(), properties.events().token(), builder, json, transport);
    }

    @Bean
    CatalogNames catalogNames(
            ExperienceProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpCatalogNames(
                properties.catalog().url(), properties.catalog().token(), builder, json, transport);
    }

    @Bean
    CardService cardService(
            CardStore store,
            EventCards events,
            CatalogNames catalog,
            UnitOfWork transaction,
            ExperienceProperties properties) {
        return new CardService(store, events, catalog, transaction, scopes(properties));
    }

    @Bean
    NavigationService navigationService(
            ProjectionStore store, UnitOfWork transaction, ExperienceProperties properties) {
        return new NavigationService(store, transaction, Clock.systemUTC(), properties.sportOrder());
    }

    @Bean
    StreamService streamService(
            StreamStore stream,
            ProjectionStore store,
            UnitOfWork transaction,
            ExperienceProperties properties,
            OfferViews views) {
        return new StreamService(stream, store, transaction, Clock.systemUTC(), scopes(properties), views);
    }

    @Bean
    SessionService sessionService(SessionStore sessions, ServiceAuthProperties callers, UnitOfWork transaction) {
        return new SessionService(sessions, new ConfiguredIssuers(callers), transaction, Clock.systemUTC());
    }

    @Bean
    RebuildService rebuildService(
            CardStore cards,
            ProjectionStore store,
            FeedPosition feed,
            BoardSnapshots snapshots,
            UnitOfWork transaction,
            ExperienceProperties properties,
            Environment environment,
            TickerService ticker) {
        return new RebuildService(
                cards,
                store,
                feed,
                snapshots,
                transaction,
                scopes(properties),
                environment.containsProperty("ebenyra.broker.bootstrap"),
                ticker);
    }

    /** More than one thread, so that a slow read of trading holds up neither the sweep nor the cards. */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("experience-");
        return scheduler;
    }

    @Bean
    TickerReadService tickerReadService(
            TickerStore ticker,
            ProjectionStore view,
            SessionService sessions,
            UnitOfWork transaction,
            Environment environment) {
        return new TickerReadService(
                ticker,
                view,
                sessions,
                transaction,
                Clock.systemUTC(),
                environment.containsProperty("ebenyra.broker.bootstrap"));
    }

    @Bean
    ProjectionService projectionService(
            Deliveries deliveries, ProjectionStore store, UnitOfWork transaction, TickerService ticker) {
        return new ProjectionService(deliveries, store, transaction, ticker);
    }

    @Bean
    TradingFeed tradingFeed(
            ExperienceProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        var trading = properties.trading();
        if (trading == null) {
            return (scope, since, after) -> List.of();
        }
        return new HttpTradingFeed(trading.url(), trading.token(), builder, json, transport);
    }

    @Bean
    TickerService tickerService(TickerStore ticker, TradingFeed feed, UnitOfWork transaction) {
        return new TickerService(ticker, feed, transaction, Clock.systemUTC());
    }

    @Bean
    OfferViews offerViews(ProjectionStore store, ExperienceProperties properties) {
        Map<Scope, UUID> mainProfiles = properties.mainProfiles().stream()
                .map(entry -> entry.split("/", 3))
                .collect(Collectors.toMap(
                        parts -> new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1])),
                        parts -> UUID.fromString(parts[2])));
        return new OfferViews(store, mainProfiles, groups(properties));
    }

    @Bean
    QueryService queryService(
            ProjectionStore store,
            StreamStore stream,
            UnitOfWork transaction,
            ServiceAuthProperties callers,
            OfferViews views) {
        CallerPolicy.requireExplicitScopes(
                callers,
                Set.of("experience:read", "experience:rebuild", "stream:read", "trading:ticker", "ticker:read"));
        return new QueryService(store, stream, transaction, Clock.systemUTC(), views);
    }

    /** A market named twice stops the service: which entry holds would be an accident of order. */
    private static MarketGroups groups(ExperienceProperties properties) {
        var grouping = properties.grouping();
        if (grouping == null) {
            return new MarketGroups(0, Map.of());
        }
        // An entry that could match nothing is a mistake of whoever wrote it.
        boolean named = grouping.markets().stream()
                .allMatch(entry -> entry.sportId() != null
                        && entry.templateId() != null
                        && entry.templateRevision() > 0
                        && entry.periodCode() != null
                        && !entry.periodCode().isBlank()
                        && entry.group() != null);
        if (!named || !grouping.markets().isEmpty() && grouping.version() < 1) {
            throw new IllegalStateException(
                    "A market group names a sport, a template, its revision, a period and a version");
        }
        return new MarketGroups(
                grouping.version(),
                grouping.markets().stream()
                        .collect(Collectors.toMap(
                                entry -> new MarketType(
                                        entry.sportId(),
                                        entry.templateId(),
                                        entry.templateRevision(),
                                        entry.periodCode()),
                                ExperienceProperties.Grouping.Entry::group)));
    }

    private static List<Scope> scopes(ExperienceProperties properties) {
        return properties.scopes().stream()
                .map(scope -> scope.split("/", 2))
                .map(parts -> new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1])))
                .toList();
    }
}
