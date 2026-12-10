package com.ebenyra.recoverycontrol.adapter.out.metrics;

import com.ebenyra.recoverycontrol.application.port.AnchorMetrics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@code ebenyra_recovery_anchor_enabled} is 1 when an anchor is configured. {@code ebenyra_recovery_anchor_rollback_detected}
 * is 1 from the first detection of a rollback, a fork or a shrinking anchor, and stays 1 for the life of the process.
 * {@code ebenyra_recovery_anchor_last_verified_timestamp_seconds} is the last verification that passed, and
 * {@code ebenyra_recovery_anchor_sequence} the newest commitment that this process appended or read.
 */
public final class MicrometerAnchorMetrics implements AnchorMetrics {

    private final MeterRegistry meters;
    private final AtomicInteger enabled;
    private final AtomicInteger detected = new AtomicInteger();
    private final AtomicLong lastVerified = new AtomicLong();
    private final AtomicLong sequence = new AtomicLong();

    public MicrometerAnchorMetrics(MeterRegistry meters, boolean configured) {
        this.meters = meters;
        this.enabled = new AtomicInteger(configured ? 1 : 0);
        // A gauge holds its state weakly: these fields keep it alive for as long as the metrics exist.
        Gauge.builder("ebenyra.recovery.anchor.enabled", enabled, AtomicInteger::get)
                .description("1 when an anchor of control head commitments is configured")
                .tag("adapter", "sandbox")
                .register(meters);
        Gauge.builder("ebenyra.recovery.anchor.rollback.detected", detected, AtomicInteger::get)
                .description("1 once a rollback, a fork or a shrinking anchor was detected")
                .register(meters);
        Gauge.builder("ebenyra.recovery.anchor.last.verified.timestamp.seconds", lastVerified, AtomicLong::get)
                .description("Epoch seconds of the last verification of the anchor that passed")
                .register(meters);
        Gauge.builder("ebenyra.recovery.anchor.sequence", sequence, AtomicLong::get)
                .description("The newest anchor sequence that this process appended")
                .register(meters);
        meters.counter("ebenyra.recovery.anchor.failures", "kind", "UNAVAILABLE");
    }

    @Override
    public void verified(String state) {
        meters.counter("ebenyra.recovery.anchor.verifications", "state", state).increment();
        if (state.equals("VERIFIED")) {
            lastVerified.set(System.currentTimeMillis() / 1000);
        } else if (state.endsWith("_DETECTED") || state.equals("ANCHOR_REGRESSION")) {
            detected.set(1);
        }
    }

    @Override
    public void appended(long anchorSequence) {
        sequence.set(anchorSequence);
    }

    @Override
    public void failed(String kind) {
        meters.counter("ebenyra.recovery.anchor.failures", "kind", kind).increment();
    }
}
