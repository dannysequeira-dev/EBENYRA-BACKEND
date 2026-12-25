package com.ebenyra.marketpublication.config;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.dataaccess.CommandReceipts;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.marketpublication.adapter.out.http.HttpFixtures;
import com.ebenyra.marketpublication.application.BoardService;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Fixtures;
import java.time.Clock;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S14. */
@Configuration(proxyBeanMethods = false)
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
    BoardService boardService(
            BoardStore store,
            BoardFacts facts,
            Fixtures fixtures,
            IdempotentCommands commands,
            UnitOfWork transaction,
            PublicationProperties properties,
            ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("board:read", "board:write"));
        return new BoardService(
                store, facts, fixtures, commands, transaction, Clock.systemUTC(), properties.maxAuthorityAge());
    }
}
