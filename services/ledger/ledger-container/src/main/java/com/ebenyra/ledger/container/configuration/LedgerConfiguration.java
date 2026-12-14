package com.ebenyra.ledger.container.configuration;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.RecoveryEpochHeaderFilter;
import com.ebenyra.ledger.application.rest.controllers.LedgerController;
import com.ebenyra.ledger.dataaccess.journal.adapters.JdbcJournalRepository;
import com.ebenyra.ledger.dataaccess.journal.adapters.JdbcPlayerCashPositions;
import com.ebenyra.ledger.dataaccess.outbox.OutboxJournalEventPublisher;
import com.ebenyra.ledger.domain.service.ports.dataaccess.JournalRepository;
import com.ebenyra.ledger.domain.service.ports.dataaccess.PlayerCashPositions;
import com.ebenyra.ledger.domain.service.ports.input.service.JournalCommandService;
import com.ebenyra.ledger.domain.service.ports.input.service.LedgerQueryService;
import com.ebenyra.ledger.domain.service.ports.output.JournalEventPublisher;
import com.ebenyra.ledger.domain.service.services.JournalCommandServiceImpl;
import com.ebenyra.ledger.domain.service.services.LedgerQueryServiceImpl;
import java.util.List;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The composition root of S28. */
@Configuration(proxyBeanMethods = false)
@Import(FenceConfiguration.class)
public class LedgerConfiguration {

    /** The effect commands that Transactions sends to the Ledger carry the epoch of the sender. */
    @Bean
    FilterRegistrationBean<RecoveryEpochHeaderFilter> recoveryEpochFilter(FenceMonitor monitor) {
        FilterRegistrationBean<RecoveryEpochHeaderFilter> bean =
                new FilterRegistrationBean<>(new RecoveryEpochHeaderFilter(
                        monitor, List.of("/internal/v1/journals", "/internal/v1/journals/*/reversal")));
        // After authentication, before any handler.
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return bean;
    }

    @Bean
    JdbcJournalRepository jdbcJournalRepository(JdbcClient jdbc) {
        return new JdbcJournalRepository(jdbc);
    }

    @Bean
    JdbcPlayerCashPositions jdbcPlayerCashPositions(JdbcClient jdbc) {
        return new JdbcPlayerCashPositions(jdbc);
    }

    @Bean
    OutboxJournalEventPublisher outboxJournalEventPublisher(OutboxWriter outbox) {
        return new OutboxJournalEventPublisher(outbox);
    }

    @Bean
    LedgerController ledgerController(JournalCommandService commands, LedgerQueryService queries) {
        return new LedgerController(commands, queries);
    }

    @Bean
    JournalCommandService journalCommandService(
            JournalRepository journals, JournalEventPublisher events, UnitOfWork transaction) {
        return new JournalCommandServiceImpl(journals, events, transaction);
    }

    @Bean
    LedgerQueryService ledgerQueryService(
            JournalRepository journals, PlayerCashPositions positions, UnitOfWork transaction) {
        return new LedgerQueryServiceImpl(journals, positions, transaction);
    }
}
