package com.ebenyra.reconciliation.config;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration;
import com.ebenyra.infrastructure.recoveryadmission.FenceProperties;
import com.ebenyra.reconciliation.adapter.out.http.HttpRecoveryEvidence;
import com.ebenyra.reconciliation.adapter.out.http.HttpSources;
import com.ebenyra.reconciliation.application.ReconciliationService;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.application.port.RecoveryControlEvidence;
import com.ebenyra.reconciliation.application.port.RecoverySources;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;

/** The composition root of S29. */
@Configuration(proxyBeanMethods = false)
@Import(FenceConfiguration.class)
public class ReconciliationConfiguration {

    @Bean
    HttpSources sources(
            SourceProperties sources,
            ReconciliationProperties settings,
            RestClient.Builder builder,
            TransportPolicy transport) {
        return new HttpSources(
                sources.walletUrl(),
                sources.walletToken(),
                sources.walletFreezeToken(),
                sources.ledgerUrl(),
                sources.ledgerToken(),
                sources.transactionsUrl(),
                sources.transactionsToken(),
                sources.connectTimeout(),
                sources.readTimeout(),
                settings.pageSize(),
                builder,
                transport);
    }

    @Bean
    HttpRecoveryEvidence recoveryEvidence(
            FenceProperties fence, RestClient.Builder builder, TransportPolicy transport) {
        return new HttpRecoveryEvidence(fence, builder, transport);
    }

    @Bean
    ReconciliationService reconciliationService(
            WalletSource wallets,
            LedgerSource ledger,
            InFlightOperations operations,
            WalletFreeze freezer,
            ReconciliationRuns runs,
            ReconciliationEvents events,
            ReconciliationMetrics metrics,
            UnitOfWork transaction,
            RecoverySources recovery,
            RecoveryControlEvidence evidence,
            AdmissionGate epochs,
            ReconciliationProperties settings) {
        return new ReconciliationService(
                wallets,
                ledger,
                operations,
                freezer,
                runs,
                events,
                metrics,
                transaction,
                settings.parallelism(),
                settings.attempts(),
                settings.retryDelay(),
                recovery,
                evidence,
                epochs);
    }
}
