package com.ebenyra.reconciliation.config;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.reconciliation.adapter.in.schedule.RoutineSweepScheduler;
import com.ebenyra.reconciliation.adapter.out.metrics.MicrometerSweepMetrics;
import com.ebenyra.reconciliation.adapter.out.sweeps.ConfiguredSweepScopes;
import com.ebenyra.reconciliation.adapter.out.sweeps.FenceSweepAdmission;
import com.ebenyra.reconciliation.application.port.SweepAdmission;
import com.ebenyra.reconciliation.application.port.SweepMetrics;
import com.ebenyra.reconciliation.application.port.SweepScopes;
import com.ebenyra.reconciliation.application.port.Sweeps;
import com.ebenyra.reconciliation.application.schedule.RoutineSweepService;
import com.ebenyra.reconciliation.domain.SweepPrincipal;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the schedule of routine reconciliation. The metrics exist whether the schedule is on or not, so that a
 * deployment that turned it off reads 0 and never looks stale; the service and the scheduler exist only when it is on.
 */
@Configuration(proxyBeanMethods = false)
public class SweepConfiguration {

    @Bean
    SweepMetrics sweepMetrics(MeterRegistry meters, SweepProperties schedule) {
        return new MicrometerSweepMetrics(meters, schedule.enabled());
    }

    @Bean
    @ConditionalOnProperty(prefix = "ebenyra.reconciliation.schedule", name = "enabled", havingValue = "true")
    SweepScopes sweepScopes(SweepProperties schedule) {
        return new ConfiguredSweepScopes(schedule.scopes().stream()
                .map(entry -> new Scope(entry.tenantId(), entry.bookId()))
                .toList());
    }

    @Bean
    @ConditionalOnProperty(prefix = "ebenyra.reconciliation.schedule", name = "enabled", havingValue = "true")
    SweepAdmission sweepAdmission(FenceMonitor monitor) {
        return new FenceSweepAdmission(monitor);
    }

    @Bean
    @ConditionalOnProperty(prefix = "ebenyra.reconciliation.schedule", name = "enabled", havingValue = "true")
    RoutineSweepService routineSweepService(
            Sweeps sweeps,
            SweepScopes scopes,
            SweepAdmission admission,
            SweepMetrics metrics,
            com.ebenyra.reconciliation.application.ReconciliationService reconciliation,
            SweepProperties schedule) {
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        return new RoutineSweepService(
                sweeps,
                scopes,
                admission,
                metrics,
                reconciliation,
                executor,
                new RoutineSweepService.Settings(
                        schedule.scopeTimeout(), schedule.attempts(), schedule.backoff(), schedule.lease()),
                schedule.principal() + "/" + UUID.randomUUID());
    }

    @Bean
    @ConditionalOnProperty(prefix = "ebenyra.reconciliation.schedule", name = "enabled", havingValue = "true")
    RoutineSweepScheduler routineSweepScheduler(RoutineSweepService service, SweepProperties schedule) {
        return new RoutineSweepScheduler(
                service,
                new SweepPrincipal(schedule.principal(), Set.of(SweepPrincipal.ROUTINE_RUN)),
                schedule.initialDelay(),
                schedule.interval(),
                schedule.shutdownGrace());
    }
}
