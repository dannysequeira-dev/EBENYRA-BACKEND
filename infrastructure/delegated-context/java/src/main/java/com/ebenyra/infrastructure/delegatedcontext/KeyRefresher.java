package com.ebenyra.infrastructure.delegatedcontext;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Reads the key set at start and every 60 s. A service starts without S02 and refuses contexts until it has keys. */
public final class KeyRefresher implements AutoCloseable {

    private final ScheduledExecutorService schedule = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("delegated-context-keys").daemon().factory());

    public KeyRefresher(KeySet keys) {
        schedule.scheduleWithFixedDelay(keys::refresh, 0, 60, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        schedule.shutdownNow();
    }
}
