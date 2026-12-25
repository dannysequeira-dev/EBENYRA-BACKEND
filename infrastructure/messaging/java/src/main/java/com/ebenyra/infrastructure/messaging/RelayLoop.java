package com.ebenyra.infrastructure.messaging;

import com.ebenyra.infrastructure.outbox.OutboxRelay;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** Runs the relay on one thread. A failure is logged and tried again; the outbox keeps the facts. */
final class RelayLoop implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(RelayLoop.class);

    private final OutboxRelay relay;
    private final KafkaFactSink sink;
    private final Duration delay;
    private ScheduledExecutorService executor;

    RelayLoop(OutboxRelay relay, KafkaFactSink sink, Duration delay) {
        this.relay = relay;
        this.sink = sink;
        this.delay = delay;
    }

    @Override
    public synchronized void start() {
        executor = Executors.newSingleThreadScheduledExecutor(task -> new Thread(task, "fact-relay"));
        executor.scheduleWithFixedDelay(this::once, delay.toMillis(), delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void once() {
        try {
            relay.relay(100);
        } catch (RuntimeException failed) {
            LOG.warn("Relaying facts failed and is tried again", failed);
        }
    }

    @Override
    public synchronized void stop() {
        if (executor != null) {
            executor.shutdown();
            try {
                executor.awaitTermination(10, TimeUnit.SECONDS);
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
}
