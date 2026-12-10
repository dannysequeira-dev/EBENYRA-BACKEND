package com.ebenyra.reconciliation.adapter.in.schedule;

import com.ebenyra.reconciliation.application.schedule.RoutineSweepService;
import com.ebenyra.reconciliation.domain.SweepPrincipal;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Ticks the schedule. It is built only when the deployment turns the schedule on, never overlaps its own ticks, and on
 * stop it lets the scope that is running finish, which marks the sweep interrupted. A tick that throws is logged and the
 * schedule carries on. It decides nothing: every tick is one call of the use case.
 */
public final class RoutineSweepScheduler implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(RoutineSweepScheduler.class);

    private final RoutineSweepService service;
    private final SweepPrincipal principal;
    private final Duration initialDelay;
    private final Duration interval;
    private final Duration grace;
    private ScheduledExecutorService ticks;
    private volatile boolean running;

    public RoutineSweepScheduler(
            RoutineSweepService service,
            SweepPrincipal principal,
            Duration initialDelay,
            Duration interval,
            Duration grace) {
        this.service = service;
        this.principal = principal;
        this.initialDelay = initialDelay;
        this.interval = interval;
        this.grace = grace;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        try {
            service.abandonStale();
        } catch (RuntimeException failure) {
            // The next tick abandons an expired sweep as well; a database that is down now is not a reason not to
            // start.
            LOG.warn("Abandoned sweeps could not be marked at startup: {}", failure.toString());
        }
        ticks = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "routine-reconciliation-schedule");
            thread.setDaemon(true);
            return thread;
        });
        ticks.scheduleWithFixedDelay(this::tick, initialDelay.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
        running = true;
    }

    private void tick() {
        try {
            RoutineSweepService.Result result = service.sweep(principal);
            LOG.info("Routine reconciliation tick: {}", result);
        } catch (RuntimeException failure) {
            LOG.error("Routine reconciliation tick failed: {}", failure.toString());
        }
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        service.requestStop();
        ticks.shutdown();
        try {
            if (!ticks.awaitTermination(grace.toMillis(), TimeUnit.MILLISECONDS)) {
                LOG.warn("A sweep did not end within {}; its lease will expire and another instance takes over", grace);
                ticks.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            ticks.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Stop before the web server and the pools go: the sweep needs both while it finishes its scope.
        return Integer.MAX_VALUE;
    }
}
