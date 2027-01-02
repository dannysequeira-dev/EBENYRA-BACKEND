package com.ebenyra.playeraccount.adapter.in.scheduling;

import com.ebenyra.playeraccount.application.EpochService;
import com.ebenyra.playeraccount.application.WitnessService;
import com.ebenyra.playeraccount.application.WorkloadService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reads the epoch, the alarm and the unanswered protective requests for the metrics, and opens a new epoch without
 * waiting for a request. No label names a tenant or a book.
 */
@Component
public class PlayerAccountMonitor {

    private static final Logger LOG = LoggerFactory.getLogger(PlayerAccountMonitor.class);

    private final EpochService epochs;
    private final WitnessService witness;
    private final WorkloadService accounts;
    private final AtomicReference<EpochService.Status> status =
            new AtomicReference<>(new EpochService.Status(true, -1, 0));
    private final AtomicLong alarm = new AtomicLong();
    private final AtomicLong requests = new AtomicLong();

    public PlayerAccountMonitor(
            EpochService epochs, WitnessService witness, WorkloadService accounts, MeterRegistry meters) {
        this.epochs = epochs;
        this.witness = witness;
        this.accounts = accounts;
        Gauge.builder("ebenyra.players.identity.alarm", alarm, AtomicLong::get).register(meters);
        Gauge.builder("ebenyra.players.protective.requests.open", requests, AtomicLong::get)
                .register(meters);
        Gauge.builder("ebenyra.players.closed", status, value -> value.get().closed() ? 1 : 0)
                .register(meters);
        Gauge.builder(
                        "ebenyra.players.security.epoch",
                        status,
                        value -> value.get().stored())
                .register(meters);
        Gauge.builder(
                        "ebenyra.players.epoch.floor",
                        status,
                        value -> value.get().floor())
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${ebenyra.players.monitor-delay:5s}")
    public void observe() {
        try {
            status.set(epochs.status());
            alarm.set(witness.alarmRaised() ? 1 : 0);
            if (!status.get().closed()) {
                epochs.requireOpen();
                requests.set(accounts.openProtectiveRequests());
            }
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The state of the service could not be read: {}",
                    unavailable.getClass().getSimpleName());
        }
    }
}
