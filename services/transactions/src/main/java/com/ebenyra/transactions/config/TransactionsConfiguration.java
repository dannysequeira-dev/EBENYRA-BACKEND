package com.ebenyra.transactions.config;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.FenceProperties;
import com.ebenyra.transactions.adapter.out.http.HttpOwnerReceipts;
import com.ebenyra.transactions.adapter.out.http.HttpRecoveryEvidence;
import com.ebenyra.transactions.adapter.out.http.HttpSagaSteps;
import com.ebenyra.transactions.application.MoneyPermissions;
import com.ebenyra.transactions.application.MoneyService;
import com.ebenyra.transactions.application.QuarantineLiftService;
import com.ebenyra.transactions.application.QuarantineService;
import com.ebenyra.transactions.application.ReassertionService;
import com.ebenyra.transactions.application.RecoveryService;
import com.ebenyra.transactions.application.ReservationExpiryService;
import com.ebenyra.transactions.application.SagaEngine;
import com.ebenyra.transactions.application.SagaRecoveryService;
import com.ebenyra.transactions.application.UnfinishedOperationResolver;
import com.ebenyra.transactions.application.port.IncidentLock;
import com.ebenyra.transactions.application.port.IntentDecisions;
import com.ebenyra.transactions.application.port.MoneyMetrics;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.application.port.OperationEvents;
import com.ebenyra.transactions.application.port.OwnerReceipts;
import com.ebenyra.transactions.application.port.ProtectionGuard;
import com.ebenyra.transactions.application.port.QuarantineLifts;
import com.ebenyra.transactions.application.port.Quarantines;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.application.port.Reservations;
import com.ebenyra.transactions.application.port.RestoreRecords;
import com.ebenyra.transactions.application.port.ResumeRequests;
import com.ebenyra.transactions.application.port.SagaSteps;
import com.ebenyra.transactions.domain.AmountBounds;
import com.ebenyra.transactions.domain.Backoff;
import com.ebenyra.transactions.domain.ReservationExpiry;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S25. */
@Configuration(proxyBeanMethods = false)
@Import(FenceConfiguration.class)
public class TransactionsConfiguration {

    @Bean
    SagaSteps sagaSteps(
            DownstreamProperties downstream,
            RestClient.Builder builder,
            JsonMapper json,
            TransportPolicy transport,
            FenceMonitor fence) {
        return new HttpSagaSteps(
                downstream.walletUrl(),
                downstream.walletToken(),
                downstream.ledgerUrl(),
                downstream.ledgerToken(),
                downstream.connectTimeout(),
                downstream.readTimeout(),
                builder,
                json,
                transport,
                fence);
    }

    /** Read only: the receipts and journals that the owners hold, for the recovery of unfinished operations. */
    @Bean
    OwnerReceipts ownerReceipts(
            DownstreamProperties downstream, RestClient.Builder builder, JsonMapper json, TransportPolicy transport) {
        return new HttpOwnerReceipts(
                downstream.walletUrl(),
                downstream.walletToken(),
                downstream.ledgerUrl(),
                downstream.ledgerToken(),
                downstream.connectTimeout(),
                downstream.readTimeout(),
                builder,
                json,
                transport);
    }

    @Bean
    SagaEngine sagaEngine(
            MoneyOperations operations,
            Reservations reservations,
            SagaSteps steps,
            OperationEvents events,
            MoneyMetrics metrics,
            UnitOfWork transaction,
            RecoveryProperties recovery,
            DownstreamProperties downstream) {
        return new SagaEngine(
                operations,
                reservations,
                steps,
                events,
                metrics,
                transaction,
                new Backoff(recovery.backoffInitial(), recovery.backoffMax()),
                recovery.lease(),
                downstream.readTimeout());
    }

    @Bean
    ReservationExpiry reservationExpiry(ReservationProperties reservations) {
        return new ReservationExpiry(reservations.expiry(), reservations.expiryBatchSize());
    }

    @Bean
    MoneyService moneyService(
            MoneyOperations operations,
            Reservations reservations,
            IntentDecisions decisions,
            ProtectionGuard guard,
            SagaEngine engine,
            UnitOfWork transaction,
            MoneyLimits limits,
            ReservationExpiry expiry,
            RecoveryProperties recovery,
            Quarantines quarantines) {
        return new MoneyService(
                operations,
                reservations,
                decisions,
                guard,
                engine,
                transaction,
                new AmountBounds(limits.maxOperationAmount()),
                expiry,
                recovery.lease(),
                quarantines);
    }

    @Bean
    HttpRecoveryEvidence recoveryEvidence(
            FenceProperties fence, RestClient.Builder builder, TransportPolicy transport) {
        return new HttpRecoveryEvidence(fence, builder, transport);
    }

    @Bean
    UnfinishedOperationResolver unfinishedOperationResolver(
            MoneyOperations operations,
            Reservations reservations,
            OperationEvents events,
            OwnerReceipts receipts,
            RestoreRecords records,
            MoneyMetrics metrics,
            UnitOfWork transaction) {
        return new UnfinishedOperationResolver(
                operations, reservations, events, receipts, records, metrics, transaction);
    }

    @Bean
    ReassertionService reassertionService(
            RestoreRecords records,
            MoneyOperations operations,
            SagaSteps steps,
            RecoveryControlEvidence evidence,
            AdmissionGate gate,
            UnitOfWork transaction,
            IncidentLock lock,
            UnfinishedOperationResolver resolver) {
        return new ReassertionService(records, operations, steps, evidence, gate, transaction, lock, resolver);
    }

    @Bean
    QuarantineService quarantineService(
            Quarantines quarantines, RecoveryControlEvidence evidence, AdmissionGate gate, UnitOfWork transaction) {
        return new QuarantineService(quarantines, evidence, gate, transaction);
    }

    /**
     * The lift trusts the roots, the minimum trust version and the state key of the configuration of this service,
     * which a restore cannot bring back, and never a table of its own database.
     */
    @Bean
    QuarantineLiftService quarantineLiftService(
            Quarantines quarantines,
            QuarantineLifts lifts,
            MoneyOperations operations,
            Reservations reservations,
            RecoveryControlEvidence evidence,
            AdmissionGate gate,
            UnitOfWork transaction,
            FenceProperties fence) {
        return new QuarantineLiftService(
                quarantines,
                lifts,
                operations,
                reservations,
                evidence,
                gate,
                transaction,
                new QuarantineLiftService.Trust(fence.policy(), fence.stateKey()),
                java.time.Clock.systemUTC());
    }

    @Bean
    SagaRecoveryService sagaRecoveryService(
            MoneyOperations operations, SagaEngine engine, UnitOfWork transaction, RecoveryProperties recovery) {
        return new SagaRecoveryService(operations, engine, transaction, recovery.lease(), recovery.batchSize());
    }

    @Bean
    ReservationExpiryService reservationExpiryService(
            Reservations reservations,
            MoneyService money,
            ReservationExpiry expiry,
            MoneyMetrics metrics,
            UnitOfWork transaction) {
        return new ReservationExpiryService(reservations, money, expiry, metrics, transaction);
    }

    /** A dangerous grant stops the service, so configuration alone cannot introduce one. */
    @Bean
    @Lazy(false)
    InitializingBean recoveryCredentialRules(ServiceAuthProperties auth) {
        return () -> {
            CallerPolicy.requireExplicitScopes(
                    auth,
                    Set.of(
                            MoneyPermissions.RECOVERY_READ,
                            MoneyPermissions.RECOVERY_REQUEST,
                            MoneyPermissions.RECOVERY_APPROVE,
                            MoneyPermissions.RESTORE_QUARANTINE,
                            MoneyPermissions.RESTORE_LIFT));
            CallerPolicy.requireSeparation(auth, MoneyPermissions.RECOVERY_REQUEST, MoneyPermissions.RECOVERY_APPROVE);
        };
    }

    @Bean
    RecoveryService recoveryService(ResumeRequests requests, OperationEvents events, UnitOfWork transaction) {
        return new RecoveryService(requests, events, transaction);
    }
}
