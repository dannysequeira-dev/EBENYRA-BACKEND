package com.ebenyra.reconciliation.adapter.out.metrics;

import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.RunStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** The counters that dashboards read. */
@Component
public class MicrometerReconciliationMetrics implements ReconciliationMetrics {

    private final MeterRegistry meters;

    public MicrometerReconciliationMetrics(MeterRegistry meters) {
        this.meters = meters;
    }

    @Override
    public void runFinished(RunStatus status) {
        meters.counter("ebenyra.reconciliation.runs", "status", status.name()).increment();
    }

    @Override
    public void discrepancyRecorded(Evaluator.Kind kind) {
        meters.counter("ebenyra.reconciliation.discrepancies", "kind", kind.name())
                .increment();
    }
}
