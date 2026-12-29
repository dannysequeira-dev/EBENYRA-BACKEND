package com.ebenyra.experiencequery.adapter.in.scheduling;

import com.ebenyra.experiencequery.application.CardService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Fills missing event cards between player requests. */
@Component
public class CardWorker {

    private static final Logger LOG = LoggerFactory.getLogger(CardWorker.class);

    private final CardService cards;
    private final AtomicInteger unresolved = new AtomicInteger();
    // Read and written by the scheduler's one thread.
    private boolean failing;

    public CardWorker(CardService cards, MeterRegistry meters) {
        this.cards = cards;
        Gauge.builder("ebenyra.experience.cards.unresolved", unresolved, AtomicInteger::get)
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${ebenyra.experience.card-delay:1s}")
    public void fill() {
        try {
            CardService.Pass pass = cards.fill();
            unresolved.set(pass.missing());
            // Once per run of failures, not once a second.
            if (pass.failure() != null && !failing) {
                LOG.warn("No event card could be read for an event of the board: {}", pass.failure());
            }
            failing = pass.failure() != null;
        } catch (RuntimeException failed) {
            LOG.warn("Filling event cards failed and is tried again", failed);
        }
    }
}
