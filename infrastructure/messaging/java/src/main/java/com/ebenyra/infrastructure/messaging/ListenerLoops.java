package com.ebenyra.infrastructure.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.List;
import org.springframework.context.SmartLifecycle;

/** One loop per consumed producer, started and stopped together. */
final class ListenerLoops implements SmartLifecycle, MeterBinder {

    private final List<ListenerLoop> loops;

    ListenerLoops(List<ListenerLoop> loops) {
        this.loops = List.copyOf(loops);
    }

    @Override
    public void start() {
        loops.forEach(ListenerLoop::start);
    }

    @Override
    public void stop() {
        loops.forEach(ListenerLoop::stop);
    }

    @Override
    public boolean isRunning() {
        return loops.stream().anyMatch(ListenerLoop::isRunning);
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        loops.forEach(loop -> loop.bindTo(registry));
    }
}
