package com.ebenyra.transactions.adapter.in.metrics;

import com.ebenyra.transactions.application.SagaRecoveryService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/** A scrape pulls the backlog, so the gauges are an inbound adapter. */
@Component
public class BacklogGauges implements MeterBinder {

    private final SagaRecoveryService recovery;

    public BacklogGauges(SagaRecoveryService recovery) {
        this.recovery = recovery;
    }

    @Override
    public void bindTo(MeterRegistry meters) {
        Gauge.builder(
                        "ebenyra.money.operations.pending",
                        recovery,
                        r -> r.backlog().pending())
                .register(meters);
        Gauge.builder(
                        "ebenyra.money.operations.blocked",
                        recovery,
                        r -> r.backlog().blocked())
                .register(meters);
        Gauge.builder(
                        "ebenyra.money.operations.oldest.pending.seconds",
                        recovery,
                        r -> r.backlog().oldestPendingSeconds())
                .register(meters);
    }
}
