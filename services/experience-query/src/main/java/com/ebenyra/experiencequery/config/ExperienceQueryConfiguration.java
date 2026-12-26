package com.ebenyra.experiencequery.config;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.experiencequery.application.ProjectionService;
import com.ebenyra.experiencequery.application.QueryService;
import com.ebenyra.experiencequery.application.port.Deliveries;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.time.Clock;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The composition root of S35. */
@Configuration(proxyBeanMethods = false)
public class ExperienceQueryConfiguration {

    @Bean
    ProjectionService projectionService(Deliveries deliveries, ProjectionStore store, UnitOfWork transaction) {
        return new ProjectionService(deliveries, store, transaction);
    }

    @Bean
    QueryService queryService(ProjectionStore store, UnitOfWork transaction, ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("experience:read"));
        return new QueryService(store, transaction, Clock.systemUTC());
    }
}
