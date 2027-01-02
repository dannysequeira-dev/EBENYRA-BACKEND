package com.ebenyra.tenancypolicy.adapter.in.scheduling;

import com.ebenyra.tenancypolicy.application.EpochService;
import com.ebenyra.tenancypolicy.application.IdentityWitnessService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reads the epoch and the failing domains for the metrics, and opens a new epoch without waiting for a request. No
 * label names a tenant or a book.
 */
@Component
public class TenancyMonitor {

    private static final Logger LOG = LoggerFactory.getLogger(TenancyMonitor.class);

    private final EpochService epochs;
    private final AtomicReference<EpochService.Status> status =
            new AtomicReference<>(new EpochService.Status(true, -1, 0, 0));

    private final IdentityWitnessService witness;
    private final AtomicLong alarm = new AtomicLong();

    public TenancyMonitor(EpochService epochs, IdentityWitnessService witness, MeterRegistry meters) {
        this.epochs = epochs;
        this.witness = witness;
        Gauge.builder("ebenyra.tenancy.identity.alarm", alarm, AtomicLong::get).register(meters);
        Gauge.builder("ebenyra.tenancy.closed", status, value -> value.get().closed() ? 1 : 0)
                .register(meters);
        Gauge.builder(
                        "ebenyra.tenancy.security.epoch",
                        status,
                        value -> value.get().stored())
                .register(meters);
        Gauge.builder(
                        "ebenyra.tenancy.epoch.floor",
                        status,
                        value -> value.get().floor())
                .register(meters);
        Gauge.builder(
                        "ebenyra.tenancy.domains.failing",
                        status,
                        value -> value.get().failingDomains())
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${ebenyra.tenancy.monitor-delay:5s}")
    public void observe() {
        try {
            status.set(epochs.status());
            alarm.set(witness.alarmRaised() ? 1 : 0);
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The state of the service could not be read: {}",
                    unavailable.getClass().getSimpleName());
        }
    }
}
