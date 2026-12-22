package com.ebenyra.transactions.integration.metrics;

import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import io.micrometer.core.instrument.MeterRegistry;

/** The counters that dashboards and alerts read. Each series appears with its first event. */
public class MicrometerMoneyMetrics implements MoneyMetrics {

    private final MeterRegistry meters;

    public MicrometerMoneyMetrics(MeterRegistry meters) {
        this.meters = meters;
    }

    @Override
    public void operationFinished(OperationType type, OperationStatus outcome) {
        meters.counter("ebenyra.money.operations.finished", "type", type.name(), "status", outcome.name())
                .increment();
    }

    @Override
    public void sagaAttemptFailed(OperationType type) {
        meters.counter("ebenyra.money.saga.failures", "type", type.name()).increment();
    }

    @Override
    public void reservationExpired(Product product) {
        meters.counter("ebenyra.reservations.expired", "product", product.name())
                .increment();
    }

    @Override
    public void reservationExpiryFailed(Product product) {
        meters.counter("ebenyra.reservations.expiry.failures", "product", product.name())
                .increment();
    }
}
