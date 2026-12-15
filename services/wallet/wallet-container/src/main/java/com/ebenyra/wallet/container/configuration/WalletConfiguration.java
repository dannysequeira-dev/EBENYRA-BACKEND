package com.ebenyra.wallet.container.configuration;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.dataaccess.CommandReceipts;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.RecoveryEpochHeaderFilter;
import com.ebenyra.wallet.application.rest.controllers.FreezeReleaseController;
import com.ebenyra.wallet.application.rest.controllers.WalletController;
import com.ebenyra.wallet.dataaccess.outbox.OutboxWalletEventPublisher;
import com.ebenyra.wallet.dataaccess.wallet.adapters.JdbcOperationClaims;
import com.ebenyra.wallet.dataaccess.wallet.adapters.JdbcStoredReceipts;
import com.ebenyra.wallet.dataaccess.wallet.adapters.JdbcWalletHistory;
import com.ebenyra.wallet.dataaccess.wallet.adapters.JdbcWalletRepository;
import com.ebenyra.wallet.dataaccess.wallet.adapters.ReceiptRecordedCommands;
import com.ebenyra.wallet.domain.service.policies.WalletPermissions;
import com.ebenyra.wallet.domain.service.ports.dataaccess.OperationClaims;
import com.ebenyra.wallet.domain.service.ports.dataaccess.RecordedCommands;
import com.ebenyra.wallet.domain.service.ports.dataaccess.StoredReceipts;
import com.ebenyra.wallet.domain.service.ports.dataaccess.WalletHistory;
import com.ebenyra.wallet.domain.service.ports.dataaccess.WalletRepository;
import com.ebenyra.wallet.domain.service.ports.input.service.FreezeReleaseService;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletCommandService;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletQueryService;
import com.ebenyra.wallet.domain.service.ports.output.WalletEventPublisher;
import com.ebenyra.wallet.domain.service.services.FreezeReleaseServiceImpl;
import com.ebenyra.wallet.domain.service.services.WalletCommandServiceImpl;
import com.ebenyra.wallet.domain.service.services.WalletQueryServiceImpl;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S24. */
@Configuration(proxyBeanMethods = false)
@Import(FenceConfiguration.class)
public class WalletConfiguration {

    /** The effect commands that Transactions sends to the Wallet carry the epoch of the sender. */
    @Bean
    FilterRegistrationBean<RecoveryEpochHeaderFilter> recoveryEpochFilter(FenceMonitor monitor) {
        FilterRegistrationBean<RecoveryEpochHeaderFilter> bean =
                new FilterRegistrationBean<>(new RecoveryEpochHeaderFilter(
                        monitor,
                        List.of(
                                "/internal/v1/wallets/*/holds",
                                "/internal/v1/wallets/*/holds/*/capture",
                                "/internal/v1/wallets/*/holds/*/release",
                                "/internal/v1/wallets/*/holds/*/binding",
                                "/internal/v1/wallets/*/credits")));
        // After authentication, before any handler.
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return bean;
    }

    /** Declared here, not by the platform: only a service with a receipt table may have one. */
    @Bean
    IdempotentCommands idempotentCommands(JdbcClient jdbc, JsonMapper json) {
        return new CommandReceipts(jdbc, json);
    }

    @Bean
    ReceiptRecordedCommands receiptRecordedCommands(IdempotentCommands commands) {
        return new ReceiptRecordedCommands(commands);
    }

    @Bean
    JdbcWalletRepository jdbcWalletRepository(JdbcClient jdbc) {
        return new JdbcWalletRepository(jdbc);
    }

    @Bean
    JdbcWalletHistory jdbcWalletHistory(JdbcClient jdbc) {
        return new JdbcWalletHistory(jdbc);
    }

    @Bean
    JdbcOperationClaims jdbcOperationClaims(JdbcClient jdbc) {
        return new JdbcOperationClaims(jdbc);
    }

    @Bean
    JdbcStoredReceipts jdbcStoredReceipts(JdbcClient jdbc, JsonMapper json) {
        return new JdbcStoredReceipts(jdbc, json);
    }

    @Bean
    OutboxWalletEventPublisher outboxWalletEventPublisher(OutboxWriter outbox) {
        return new OutboxWalletEventPublisher(outbox);
    }

    @Bean
    WalletController walletController(WalletCommandService commands, WalletQueryService queries) {
        return new WalletController(commands, queries);
    }

    @Bean
    FreezeReleaseController freezeReleaseController(FreezeReleaseService releases) {
        return new FreezeReleaseController(releases);
    }

    @Bean
    WalletCommandService walletCommandService(
            WalletRepository wallets,
            WalletEventPublisher events,
            RecordedCommands commands,
            OperationClaims claims,
            StoredReceipts receipts,
            UnitOfWork transaction) {
        return new WalletCommandServiceImpl(
                wallets, events, commands, claims, receipts, transaction, Clock.systemUTC());
    }

    @Bean
    WalletQueryService walletQueryService(
            WalletRepository wallets, WalletHistory history, StoredReceipts receipts, UnitOfWork transaction) {
        return new WalletQueryServiceImpl(wallets, history, receipts, transaction, Clock.systemUTC());
    }

    /**
     * A dangerous grant stops the service, so configuration alone cannot introduce one. The rules
     * stand on their own: they do not depend on any use case being wired.
     */
    @Bean
    @Lazy(false)
    InitializingBean walletCredentialRules(ServiceAuthProperties auth) {
        return () -> {
            CallerPolicy.requireExplicitScopes(
                    auth,
                    Set.of(
                            WalletPermissions.FREEZE,
                            WalletPermissions.RELEASE_REQUEST,
                            WalletPermissions.RELEASE_APPROVE));
            CallerPolicy.requireSeparation(auth, WalletPermissions.RELEASE_REQUEST, WalletPermissions.RELEASE_APPROVE);
            CallerPolicy.requireSeparation(auth, WalletPermissions.FREEZE, WalletPermissions.RELEASE_APPROVE);
        };
    }

    @Bean
    FreezeReleaseService freezeReleaseService(
            WalletRepository wallets, WalletEventPublisher events, UnitOfWork transaction) {
        return new FreezeReleaseServiceImpl(wallets, events, transaction);
    }
}
