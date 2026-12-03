package com.ebenyra.ledger.config;

import com.ebenyra.ledger.application.JournalCommandService;
import com.ebenyra.ledger.application.LedgerQueryService;
import com.ebenyra.ledger.application.port.JournalEventPublisher;
import com.ebenyra.ledger.application.port.JournalRepository;
import com.ebenyra.ledger.application.port.PlayerCashPositions;
import com.ebenyra.platform.FenceConfiguration;
import com.ebenyra.platform.FenceMonitor;
import com.ebenyra.platform.RecoveryEpochHeaderFilter;
import com.ebenyra.platform.core.UnitOfWork;
import java.util.List;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;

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
    JournalCommandService journalCommandService(
            JournalRepository journals, JournalEventPublisher events, UnitOfWork transaction) {
        return new JournalCommandService(journals, events, transaction);
    }

    @Bean
    LedgerQueryService ledgerQueryService(
            JournalRepository journals, PlayerCashPositions positions, UnitOfWork transaction) {
        return new LedgerQueryService(journals, positions, transaction);
    }
}
