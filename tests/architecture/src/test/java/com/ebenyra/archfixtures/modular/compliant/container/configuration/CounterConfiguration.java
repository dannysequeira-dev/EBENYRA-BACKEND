package com.ebenyra.archfixtures.modular.compliant.container.configuration;

import com.ebenyra.archfixtures.modular.compliant.dataaccess.counter.adapters.JdbcCounterRepository;
import com.ebenyra.archfixtures.modular.compliant.domain.service.ports.input.service.CounterApplicationService;
import com.ebenyra.archfixtures.modular.compliant.domain.service.services.CounterApplicationServiceImpl;
import com.ebenyra.archfixtures.modular.compliant.integration.notify.HttpCounterNotifier;
import com.ebenyra.common.application.ports.UnitOfWork;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

@Configuration
public class CounterConfiguration {

    @Bean
    CounterApplicationService counters(JdbcClient jdbc, RestClient client, UnitOfWork unitOfWork) {
        return new CounterApplicationServiceImpl(
                new JdbcCounterRepository(jdbc), new HttpCounterNotifier(client), unitOfWork);
    }
}
