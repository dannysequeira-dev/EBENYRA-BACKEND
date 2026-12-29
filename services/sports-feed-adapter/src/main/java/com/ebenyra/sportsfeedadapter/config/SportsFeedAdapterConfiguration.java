package com.ebenyra.sportsfeedadapter.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.sportsfeedadapter.adapter.in.scheduling.ProviderPull;
import com.ebenyra.sportsfeedadapter.adapter.out.http.HttpMarketDefinitions;
import com.ebenyra.sportsfeedadapter.adapter.out.provider.SseProviderStream;
import com.ebenyra.sportsfeedadapter.adapter.out.provider.WebSocketProviderStream;
import com.ebenyra.sportsfeedadapter.application.FeedService;
import com.ebenyra.sportsfeedadapter.application.PullService;
import com.ebenyra.sportsfeedadapter.application.port.FeedFacts;
import com.ebenyra.sportsfeedadapter.application.port.FeedStore;
import com.ebenyra.sportsfeedadapter.application.port.MarketDefinitions;
import com.ebenyra.sportsfeedadapter.application.port.ProviderStream;
import com.ebenyra.sportsfeedadapter.domain.Proposal;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S08. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(FeedProperties.class)
public class SportsFeedAdapterConfiguration {

    /** A sequence or version written with a fraction is refused, not truncated. */
    @Bean
    JsonMapperBuilderCustomizer exactNumbers() {
        return builder -> builder.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    @Bean
    MarketDefinitions marketDefinitions(
            FeedProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpMarketDefinitions(
                properties.markets().url(), properties.markets().token(), builder, json, transport);
    }

    @Bean
    FeedService feedService(
            FeedStore store,
            FeedFacts facts,
            MarketDefinitions markets,
            UnitOfWork transaction,
            FeedProperties properties,
            ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("odds:push", "feed:map", "feed:read"));
        return new FeedService(
                store,
                facts,
                markets,
                transaction,
                Clock.systemUTC(),
                new Proposal.Limits(properties.maxLifetime(), properties.maxSkew()),
                properties.quota());
    }

    /** Off unless a sandbox provider is configured. */
    @Bean
    @ConditionalOnProperty(name = "ebenyra.feed.pull.enabled", havingValue = "true")
    ProviderPull providerPull(FeedService feed, FeedProperties properties, JsonMapper json, TransportPolicy transport) {
        FeedProperties.Pull pull = properties.pull();
        if (pull.providerId() == null || pull.streamId() == null) {
            throw new IllegalStateException("A pulled stream needs its provider and stream identifiers");
        }
        return new ProviderPull(
                new PullService(feed, stream(pull, json, transport)),
                new Scope(pull.tenantId(), pull.bookId()),
                pull.providerId(),
                pull.streamId());
    }

    private static ProviderStream stream(FeedProperties.Pull pull, JsonMapper json, TransportPolicy transport) {
        Duration window = Duration.ofSeconds(2);
        return pull.protocol() == FeedProperties.Protocol.WEBSOCKET
                ? new WebSocketProviderStream(pull.url(), pull.token(), json, transport, window)
                : new SseProviderStream(pull.url(), pull.token(), json, transport, window);
    }
}
