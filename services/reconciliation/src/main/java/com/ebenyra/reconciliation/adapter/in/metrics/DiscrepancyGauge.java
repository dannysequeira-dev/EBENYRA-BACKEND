package com.ebenyra.reconciliation.adapter.in.metrics;

import com.ebenyra.reconciliation.application.ReconciliationService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/** A scrape pulls the number of open discrepant wallets, so the gauge is an inbound adapter. */
@Component
public class DiscrepancyGauge implements MeterBinder {

    private final ReconciliationService service;

    public DiscrepancyGauge(ReconciliationService service) {
        this.service = service;
    }

    @Override
    public void bindTo(MeterRegistry meters) {
        Gauge.builder("ebenyra.reconciliation.discrepant.wallets", service, ReconciliationService::discrepantWallets)
                .register(meters);
    }
}
