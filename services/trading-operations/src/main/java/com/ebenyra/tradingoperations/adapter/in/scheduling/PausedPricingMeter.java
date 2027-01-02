package com.ebenyra.tradingoperations.adapter.in.scheduling;

import com.ebenyra.tradingoperations.application.Responsibility;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/** What the alert "automatic pricing paused" watches. */
public final class PausedPricingMeter implements MeterBinder {

    private final Responsibility responsibility;

    public PausedPricingMeter(Responsibility responsibility) {
        this.responsibility = responsibility;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder(
                        "ebenyra.trading.authority.unknown.seconds",
                        responsibility,
                        paused -> paused.unknownFor().toMillis() / 1000.0)
                .register(registry);
    }
}
