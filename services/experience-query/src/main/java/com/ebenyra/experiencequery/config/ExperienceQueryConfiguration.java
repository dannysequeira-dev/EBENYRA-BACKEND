package com.ebenyra.experiencequery.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.adapter.out.http.HttpBoardSnapshots;
import com.ebenyra.experiencequery.application.ProjectionService;
import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.experiencequery.application.RebuildService;
import com.ebenyra.experiencequery.application.port.BoardSnapshots;
import com.ebenyra.experiencequery.application.port.Deliveries;
import com.ebenyra.experiencequery.application.port.FeedPosition;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S35. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ExperienceProperties.class)
public class ExperienceQueryConfiguration {

    @Bean
    BoardSnapshots boardSnapshots(
            ExperienceProperties properties, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpBoardSnapshots(
                properties.board().url(), properties.board().token(), builder, json, transport);
    }

    @Bean
    RebuildService rebuildService(
            ProjectionStore store,
            FeedPosition feed,
            BoardSnapshots snapshots,
            UnitOfWork transaction,
            ExperienceProperties properties,
            Environment environment) {
        List<Scope> scopes = properties.scopes().stream()
                .map(scope -> scope.split("/", 2))
                .map(parts -> new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1])))
                .toList();
        return new RebuildService(
                store, feed, snapshots, transaction, scopes, environment.containsProperty("ebenyra.broker.bootstrap"));
    }

    @Bean
    ProjectionService projectionService(Deliveries deliveries, ProjectionStore store, UnitOfWork transaction) {
        return new ProjectionService(deliveries, store, transaction);
    }

    @Bean
    QueryService queryService(
            ProjectionStore store,
            UnitOfWork transaction,
            ServiceAuthProperties callers,
            ExperienceProperties properties) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("experience:read", "experience:rebuild"));
        Map<Scope, UUID> mainProfiles = properties.mainProfiles().stream()
                .map(entry -> entry.split("/", 3))
                .collect(Collectors.toMap(
                        parts -> new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1])),
                        parts -> UUID.fromString(parts[2])));
        return new QueryService(store, transaction, Clock.systemUTC(), mainProfiles);
    }
}
