package com.ebenyra.experiencequery.adapter.in.scheduling;

import com.ebenyra.experiencequery.application.StreamService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Starts a new epoch of the log with the service, and records what lapses while it runs. */
@Component
public class StreamUpkeep {

    private static final Logger LOG = LoggerFactory.getLogger(StreamUpkeep.class);

    private final StreamService stream;

    public StreamUpkeep(StreamService stream) {
        this.stream = stream;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void started() {
        stream.started();
    }

    @Scheduled(fixedDelayString = "${ebenyra.experience.sweep-delay:1s}")
    public void sweep() {
        try {
            stream.sweep();
        } catch (RuntimeException failed) {
            LOG.warn("Recording what lapsed failed and is tried again", failed);
        }
    }
}
