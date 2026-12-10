package com.ebenyra.platform;

import com.ebenyra.platform.core.FenceLease;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

/**
 * What an operator watches about the recovery fence of one service: the epoch and the phase of the
 * lease it holds, how long ago it was granted, and every refusal it gave because of the fence. A
 * service without a valid lease reports epoch -1 and no phase.
 *
 * <ul>
 *   <li>{@code ebenyra_recovery_epoch}
 *   <li>{@code ebenyra_recovery_phase{phase}}: 1 for the phase of the lease, 0 for the others
 *   <li>{@code ebenyra_recovery_lease_age_seconds}: since the last lease was accepted, -1 before the first
 *   <li>{@code ebenyra_recovery_refusals_total{reason}}
 * </ul>
 */
public final class FenceMetrics implements MeterBinder {

    static final List<String> PHASES = List.of(
            "LEGACY", "OPEN", "FENCING", "FENCED", "RESTORING", "REASSERTING", "RECONCILING", "AWAITING_AUTHORIZATION");

    private final FenceMonitor monitor;

    public FenceMetrics(FenceMonitor monitor) {
        this.monitor = monitor;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder(
                        "ebenyra.recovery.epoch",
                        monitor,
                        m -> m.lease()
                                .map(FenceLease::epoch)
                                .map(Long::doubleValue)
                                .orElse(-1.0))
                .description("The recovery epoch of the lease, or -1 without a valid lease")
                .register(registry);
        for (String phase : PHASES) {
            Gauge.builder(
                            "ebenyra.recovery.phase",
                            monitor,
                            m -> m.lease()
                                            .filter(lease ->
                                                    lease.statement().phase().equals(phase))
                                            .isPresent()
                                    ? 1.0
                                    : 0.0)
                    .description("1 for the phase of the lease that this service holds")
                    .tag("phase", phase)
                    .register(registry);
        }
        Gauge.builder("ebenyra.recovery.lease.age", monitor, m -> {
                    OptionalLong age = m.leaseAgeNanos();
                    return age.isPresent() ? TimeUnit.NANOSECONDS.toMillis(age.getAsLong()) / 1000.0 : -1.0;
                })
                .baseUnit("seconds")
                .description("Time since the last lease was accepted, or -1 before the first")
                .register(registry);
        monitor.onRefusal(reason ->
                registry.counter("ebenyra.recovery.refusals", "reason", reason).increment());
    }
}
