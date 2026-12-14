package com.ebenyra.wallet.config;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.dataaccess.CommandReceipts;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.RecoveryEpochHeaderFilter;
import com.ebenyra.wallet.application.FreezeReleaseService;
import com.ebenyra.wallet.application.WalletCommandService;
import com.ebenyra.wallet.application.WalletPermissions;
import com.ebenyra.wallet.application.WalletQueryService;
import com.ebenyra.wallet.application.port.OperationClaims;
import com.ebenyra.wallet.application.port.StoredReceipts;
import com.ebenyra.wallet.application.port.WalletEventPublisher;
import com.ebenyra.wallet.application.port.WalletHistory;
import com.ebenyra.wallet.application.port.WalletRepository;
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
    WalletCommandService walletCommandService(
            WalletRepository wallets,
            WalletEventPublisher events,
            IdempotentCommands commands,
            OperationClaims claims,
            StoredReceipts receipts,
            UnitOfWork transaction) {
        return new WalletCommandService(wallets, events, commands, claims, receipts, transaction, Clock.systemUTC());
    }

    @Bean
    WalletQueryService walletQueryService(
            WalletRepository wallets, WalletHistory history, StoredReceipts receipts, UnitOfWork transaction) {
        return new WalletQueryService(wallets, history, receipts, transaction, Clock.systemUTC());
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
        return new FreezeReleaseService(wallets, events, transaction);
    }
}
