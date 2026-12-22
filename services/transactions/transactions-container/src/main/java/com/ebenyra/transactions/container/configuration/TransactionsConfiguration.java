package com.ebenyra.transactions.container.configuration;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.FenceProperties;
import com.ebenyra.transactions.application.metrics.BacklogGauges;
import com.ebenyra.transactions.application.rest.controllers.InFlightController;
import com.ebenyra.transactions.application.rest.controllers.MoneyController;
import com.ebenyra.transactions.application.rest.controllers.QuarantineLiftController;
import com.ebenyra.transactions.application.rest.controllers.RecoveryController;
import com.ebenyra.transactions.application.rest.controllers.RestoreRecoveryController;
import com.ebenyra.transactions.application.scheduling.RecoveryWorker;
import com.ebenyra.transactions.application.scheduling.ReservationExpiryWorker;
import com.ebenyra.transactions.dataaccess.operation.adapters.JdbcIntentDecisions;
import com.ebenyra.transactions.dataaccess.operation.adapters.JdbcMoneyOperations;
import com.ebenyra.transactions.dataaccess.operation.adapters.JdbcResumeRequests;
import com.ebenyra.transactions.dataaccess.outbox.OutboxOperationEvents;
import com.ebenyra.transactions.dataaccess.quarantine.adapters.JdbcQuarantineLifts;
import com.ebenyra.transactions.dataaccess.quarantine.adapters.JdbcQuarantines;
import com.ebenyra.transactions.dataaccess.reservation.adapters.JdbcReservations;
import com.ebenyra.transactions.dataaccess.restore.adapters.JdbcIncidentLock;
import com.ebenyra.transactions.dataaccess.restore.adapters.JdbcRestoreRecords;
import com.ebenyra.transactions.domain.core.policies.AmountBounds;
import com.ebenyra.transactions.domain.core.valueobjects.Backoff;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationExpiry;
import com.ebenyra.transactions.domain.service.policies.MoneyPermissions;
import com.ebenyra.transactions.domain.service.ports.dataaccess.IncidentLock;
import com.ebenyra.transactions.domain.service.ports.dataaccess.IntentDecisions;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.QuarantineLifts;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import com.ebenyra.transactions.domain.service.ports.dataaccess.ResumeRequests;
import com.ebenyra.transactions.domain.service.ports.input.service.MoneyService;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineLiftService;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineService;
import com.ebenyra.transactions.domain.service.ports.input.service.ReassertionService;
import com.ebenyra.transactions.domain.service.ports.input.service.RecoveryService;
import com.ebenyra.transactions.domain.service.ports.input.service.ReservationExpiryService;
import com.ebenyra.transactions.domain.service.ports.input.service.SagaRecoveryService;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import com.ebenyra.transactions.domain.service.ports.output.OwnerReceipts;
import com.ebenyra.transactions.domain.service.ports.output.ProtectionGuard;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.service.ports.output.SagaSteps;
import com.ebenyra.transactions.domain.service.saga.SagaEngine;
import com.ebenyra.transactions.domain.service.saga.UnfinishedOperationResolver;
import com.ebenyra.transactions.domain.service.services.ExpiryCancellation;
import com.ebenyra.transactions.domain.service.services.MoneyServiceImpl;
import com.ebenyra.transactions.domain.service.services.QuarantineLiftServiceImpl;
import com.ebenyra.transactions.domain.service.services.QuarantineServiceImpl;
import com.ebenyra.transactions.domain.service.services.ReassertionServiceImpl;
import com.ebenyra.transactions.domain.service.services.RecoveryServiceImpl;
import com.ebenyra.transactions.domain.service.services.ReservationExpiryServiceImpl;
import com.ebenyra.transactions.domain.service.services.SagaRecoveryServiceImpl;
import com.ebenyra.transactions.integration.guard.UnavailableProtectionGuard;
import com.ebenyra.transactions.integration.http.HttpOwnerReceipts;
import com.ebenyra.transactions.integration.http.HttpRecoveryEvidence;
import com.ebenyra.transactions.integration.http.HttpSagaSteps;
import com.ebenyra.transactions.integration.metrics.MicrometerMoneyMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of S25. */
@Configuration(proxyBeanMethods = false)
@Import(FenceConfiguration.class)
public class TransactionsConfiguration {

    @Bean
    JdbcIntentDecisions jdbcIntentDecisions(JdbcClient jdbc) {
        return new JdbcIntentDecisions(jdbc);
    }

    @Bean
    JdbcMoneyOperations jdbcMoneyOperations(JdbcClient jdbc) {
        return new JdbcMoneyOperations(jdbc);
    }

    @Bean
    JdbcResumeRequests jdbcResumeRequests(JdbcClient jdbc) {
        return new JdbcResumeRequests(jdbc);
    }

    @Bean
    JdbcReservations jdbcReservations(JdbcClient jdbc) {
        return new JdbcReservations(jdbc);
    }

    @Bean
    JdbcQuarantines jdbcQuarantines(JdbcClient jdbc) {
        return new JdbcQuarantines(jdbc);
    }

    @Bean
    JdbcQuarantineLifts jdbcQuarantineLifts(JdbcClient jdbc) {
        return new JdbcQuarantineLifts(jdbc);
    }

    @Bean
    JdbcRestoreRecords jdbcRestoreRecords(JdbcClient jdbc) {
        return new JdbcRestoreRecords(jdbc);
    }

    @Bean
    JdbcIncidentLock jdbcIncidentLock(ObjectProvider<DataSource> dataSources) {
        return new JdbcIncidentLock(dataSources);
    }

    @Bean
    OutboxOperationEvents outboxOperationEvents(OutboxWriter outbox) {
        return new OutboxOperationEvents(outbox);
    }

    @Bean
    MicrometerMoneyMetrics micrometerMoneyMetrics(MeterRegistry meters) {
        return new MicrometerMoneyMetrics(meters);
    }

    /** No protection provider is approved yet, so new protected activity fails closed. */
    @Bean
    UnavailableProtectionGuard unavailableProtectionGuard() {
        return new UnavailableProtectionGuard();
    }

    @Bean
    BacklogGauges backlogGauges(SagaRecoveryService recovery) {
        return new BacklogGauges(recovery);
    }

    @Bean
    MoneyController moneyController(MoneyService money) {
        return new MoneyController(money);
    }

    @Bean
    InFlightController inFlightController(MoneyService money) {
        return new InFlightController(money);
    }

    @Bean
    QuarantineLiftController quarantineLiftController(QuarantineLiftService lifts) {
        return new QuarantineLiftController(lifts);
    }

    @Bean
    RecoveryController recoveryController(RecoveryService recovery) {
        return new RecoveryController(recovery);
    }

    @Bean
    RestoreRecoveryController restoreRecoveryController(ReassertionService reassertion, QuarantineService quarantine) {
        return new RestoreRecoveryController(reassertion, quarantine);
    }

    @Bean
    @ConditionalOnBooleanProperty("ebenyra.recovery.enabled")
    RecoveryWorker recoveryWorker(SagaRecoveryService service) {
        return new RecoveryWorker(service);
    }

    @Bean
    @ConditionalOnBooleanProperty("ebenyra.recovery.enabled")
    ReservationExpiryWorker reservationExpiryWorker(ReservationExpiryService service) {
        return new ReservationExpiryWorker(service);
    }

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
    MoneyServiceImpl moneyService(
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
        return new MoneyServiceImpl(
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
        return new ReassertionServiceImpl(records, operations, steps, evidence, gate, transaction, lock, resolver);
    }

    @Bean
    QuarantineService quarantineService(
            Quarantines quarantines, RecoveryControlEvidence evidence, AdmissionGate gate, UnitOfWork transaction) {
        return new QuarantineServiceImpl(quarantines, evidence, gate, transaction);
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
        return new QuarantineLiftServiceImpl(
                quarantines,
                lifts,
                operations,
                reservations,
                evidence,
                gate,
                transaction,
                new QuarantineLiftServiceImpl.Trust(fence.policy(), fence.stateKey()),
                Clock.systemUTC());
    }

    @Bean
    SagaRecoveryService sagaRecoveryService(
            MoneyOperations operations, SagaEngine engine, UnitOfWork transaction, RecoveryProperties recovery) {
        return new SagaRecoveryServiceImpl(operations, engine, transaction, recovery.lease(), recovery.batchSize());
    }

    @Bean
    ReservationExpiryService reservationExpiryService(
            Reservations reservations,
            ExpiryCancellation cancellation,
            ReservationExpiry expiry,
            MoneyMetrics metrics,
            UnitOfWork transaction) {
        return new ReservationExpiryServiceImpl(reservations, cancellation, expiry, metrics, transaction);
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
        return new RecoveryServiceImpl(requests, events, transaction);
    }
}
