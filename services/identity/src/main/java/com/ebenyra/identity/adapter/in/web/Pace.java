package com.ebenyra.identity.adapter.in.web;

import com.ebenyra.identity.application.ResponseFloor;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * No answer, also no refusal, leaves sooner than the minimum, so that its time does not tell which work was done. The
 * minimum has to be longer than a verification under any supported parameters.
 */
public final class Pace {

    private final long minimumNanos;

    public Pace(ResponseFloor floor) {
        this.minimumNanos = floor.minimum().toNanos();
    }

    <T> T hold(Supplier<T> work) {
        long started = System.nanoTime();
        try {
            return work.get();
        } finally {
            long left = minimumNanos - (System.nanoTime() - started);
            if (left > 0) {
                try {
                    Thread.sleep(Duration.ofNanos(left));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
