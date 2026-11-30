package com.ebenyra.ledger.config;

import com.ebenyra.ledger.application.JournalCommandService;
import com.ebenyra.ledger.application.LedgerQueryService;
import com.ebenyra.ledger.application.port.JournalEventPublisher;
import com.ebenyra.ledger.application.port.JournalRepository;
import com.ebenyra.ledger.application.port.PlayerCashPositions;
import com.ebenyra.platform.core.UnitOfWork;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The composition root of S28. */
@Configuration(proxyBeanMethods = false)
public class LedgerConfiguration {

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
