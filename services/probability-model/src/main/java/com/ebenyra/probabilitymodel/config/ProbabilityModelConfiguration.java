package com.ebenyra.probabilitymodel.config;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.dataaccess.CommandReceipts;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.probabilitymodel.application.ModelService;
import com.ebenyra.probabilitymodel.application.port.ModelFacts;
import com.ebenyra.probabilitymodel.application.port.ModelStore;
import java.time.Clock;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S11. */
@Configuration(proxyBeanMethods = false)
public class ProbabilityModelConfiguration {

    @Bean
    IdempotentCommands idempotentCommands(JdbcClient jdbc, JsonMapper json) {
        return new CommandReceipts(jdbc, json);
    }

    @Bean
    ModelService modelService(
            ModelStore store,
            ModelFacts facts,
            IdempotentCommands commands,
            UnitOfWork transaction,
            ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, Set.of("models:read", "models:write", "models:approve"));
        return new ModelService(store, facts, commands, transaction, Clock.systemUTC());
    }
}
