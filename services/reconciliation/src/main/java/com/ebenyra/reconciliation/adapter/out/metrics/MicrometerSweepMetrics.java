package com.ebenyra.reconciliation.adapter.out.metrics;

import com.ebenyra.reconciliation.application.port.SweepMetrics;
import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What the schedule exports. {@code ebenyra_reconciliation_sweep_enabled} is 1 only on an instance that runs the
 * schedule, so that a stale-sweep alert fires for a deployment that turned the schedule on and never for one that did
 * not. The last complete sweep is a timestamp, and the uncovered scopes are those of the last sweep that ended.
 */
public final class MicrometerSweepMetrics implements SweepMetrics {

    private final MeterRegistry meters;
    private final AtomicLong lastComplete = new AtomicLong();
    private final AtomicLong lastEnded = new AtomicLong();
    private final AtomicInteger uncovered = new AtomicInteger();
    // A gauge holds its state weakly: these fields keep it alive for as long as the metrics exist.
    private final AtomicInteger flag;

    public MicrometerSweepMetrics(MeterRegistry meters, boolean enabled) {
        this.meters = meters;
        this.flag = new AtomicInteger(enabled ? 1 : 0);
        Gauge.builder("ebenyra.reconciliation.sweep.enabled", flag, AtomicInteger::get)
                .description("1 when this instance runs the schedule of routine reconciliation")
                .register(meters);
        Gauge.builder("ebenyra.reconciliation.sweep.last.complete.timestamp.seconds", lastComplete, AtomicLong::get)
                .description("Epoch seconds of the last sweep that covered every scope; 0 when none did")
                .register(meters);
        Gauge.builder("ebenyra.reconciliation.sweep.last.ended.timestamp.seconds", lastEnded, AtomicLong::get)
                .description("Epoch seconds of the last sweep that ended, whatever its status")
                .register(meters);
        Gauge.builder("ebenyra.reconciliation.sweep.uncovered.scopes", uncovered, AtomicInteger::get)
                .description("Scopes of the last ended sweep that produced no run")
                .register(meters);
    }

    @Override
    public void sweepFinished(SweepStatus status, Duration took, int uncoveredScopes) {
        meters.counter("ebenyra.reconciliation.sweeps", "status", status.name()).increment();
        Timer.builder("ebenyra.reconciliation.sweep.duration").register(meters).record(took);
        long now = System.currentTimeMillis() / 1000;
        lastEnded.set(now);
        uncovered.set(uncoveredScopes);
        if (status == SweepStatus.COMPLETE) {
            lastComplete.set(now);
        }
    }

    @Override
    public void scopeFinished(SweepOutcome outcome) {
        meters.counter("ebenyra.reconciliation.sweep.scopes", "outcome", outcome.name())
                .increment();
    }

    @Override
    public void sweepSkipped(String reason) {
        meters.counter("ebenyra.reconciliation.sweep.skipped", "reason", reason).increment();
    }
}
