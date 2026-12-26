package com.ebenyra.infrastructure.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** Repeats every invalidation until it is acknowledged. A failure is logged; the outbox keeps the fact. */
final class InvalidationLoop implements SmartLifecycle, MeterBinder {

    private final AtomicLong waiting = new AtomicLong();

    private static final Logger LOG = LoggerFactory.getLogger(InvalidationLoop.class);

    private final OutboxRelay relay;
    private final HttpInvalidationSink sink;
    private final Duration delay;
    private ScheduledExecutorService executor;

    InvalidationLoop(OutboxRelay relay, HttpInvalidationSink sink, Duration delay) {
        this.relay = relay;
        this.sink = sink;
        this.delay = delay;
    }

    @Override
    public synchronized void start() {
        executor = Executors.newSingleThreadScheduledExecutor(task -> new Thread(task, "invalidation-relay"));
        executor.scheduleWithFixedDelay(this::once, delay.toMillis(), delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void once() {
        try {
            relay.relayEach(100);
            waiting.set(0);
        } catch (RuntimeException failed) {
            LOG.warn("An invalidation is not acknowledged and is sent again", failed);
            count();
        }
    }

    @Override
    public synchronized void stop() {
        if (executor != null) {
            executor.shutdown();
            try {
                executor.awaitTermination(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            executor = null;
            sink.close();
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }

    private void count() {
        try {
            waiting.set(relay.unacknowledged());
        } catch (RuntimeException unread) {
            LOG.warn("Unacknowledged invalidations could not be counted", unread);
        }
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("ebenyra.invalidations.unacknowledged", waiting, AtomicLong::get)
                .register(registry);
    }
}
