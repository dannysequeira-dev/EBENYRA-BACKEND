package com.ebenyra.tradingoperations.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A worker waiting on a slow owner must not keep the others from running. */
class SchedulingTest {

    @Test
    void aBlockedWorkerDoesNotHoldTheOthersBack() throws InterruptedException {
        var scheduler = new TradingOperationsConfiguration().taskScheduler();
        scheduler.initialize();
        var release = new CountDownLatch(1);
        var others = new CountDownLatch(2);
        try {
            scheduler.scheduleWithFixedDelay(
                    () -> {
                        try {
                            release.await();
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                        }
                    },
                    Duration.ofMillis(10));
            scheduler.scheduleWithFixedDelay(others::countDown, Duration.ofMillis(10));

            assertThat(others.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            scheduler.shutdown();
        }
    }
}
