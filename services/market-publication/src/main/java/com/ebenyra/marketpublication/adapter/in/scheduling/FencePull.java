package com.ebenyra.marketpublication.adapter.in.scheduling;

import com.ebenyra.marketpublication.application.PublicationFence;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Pulls the fences every 2 s on a thread of its own, so that no other work of the service delays it. */
@Component
public class FencePull implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(FencePull.class);
    private static final Duration PERIOD = Duration.ofSeconds(2);

    private final PublicationFence fence;
    private final Counter failures;
    private ScheduledExecutorService thread;

    public FencePull(PublicationFence fence, MeterRegistry meters) {
        this.fence = fence;
        this.failures = meters.counter("ebenyra.publication.fence.pull.failures");
    }

    @Override
    public synchronized void start() {
        if (fence.enabled() && thread == null) {
            thread = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().name("fence-pull").daemon().factory());
            thread.scheduleWithFixedDelay(this::pull, 0, PERIOD.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private void pull() {
        try {
            fence.pull();
        } catch (RuntimeException failed) {
            failures.increment();
            LOG.warn("The fences could not be pulled: {}", failed.getClass().getSimpleName());
        }
    }

    @Override
    public synchronized void stop() {
        if (thread != null) {
            thread.shutdownNow();
            thread = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return thread != null;
    }
}
