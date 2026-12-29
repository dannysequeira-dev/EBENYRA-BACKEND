package com.ebenyra.tradingoperations.adapter.in.scheduling;

import com.ebenyra.tradingoperations.application.InstructionService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Finishes publications whose caller got no answer. */
@Component
public class ResumeWorker {

    private static final Logger LOG = LoggerFactory.getLogger(ResumeWorker.class);

    private final InstructionService instructions;
    private final AtomicLong open = new AtomicLong();
    private final AtomicLong oldestSeconds = new AtomicLong();

    public ResumeWorker(InstructionService instructions, MeterRegistry meters) {
        this.instructions = instructions;
        Gauge.builder("ebenyra.trading.publications.open", open, AtomicLong::get)
                .register(meters);
        Gauge.builder("ebenyra.trading.publications.oldest.seconds", oldestSeconds, AtomicLong::get)
                .register(meters);
    }

    private void measure() {
        var left = instructions.unsettled();
        open.set(left.open());
        oldestSeconds.set(left.oldest().toSeconds());
    }

    @Scheduled(fixedDelayString = "${ebenyra.trading.resume-delay:5s}")
    public void resume() {
        try {
            // Measured before the work too, so that a slow owner does not hide what is waiting.
            measure();
            instructions.resume();
            measure();
        } catch (RuntimeException failed) {
            LOG.warn("Taking up open publications failed and is tried again", failed);
        }
    }
}
