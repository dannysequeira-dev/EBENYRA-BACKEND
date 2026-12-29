package com.ebenyra.websocketgateway.adapter.in.scheduling;

import com.ebenyra.websocketgateway.application.LiveService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Asks for what changed. */
@Component
public class LivePoller {

    private static final Logger LOG = LoggerFactory.getLogger(LivePoller.class);

    private final LiveService live;

    public LivePoller(LiveService live) {
        this.live = live;
    }

    @Scheduled(fixedDelayString = "${ebenyra.realtime.poll-delay:1s}")
    public void poll() {
        try {
            live.tick();
        } catch (RuntimeException failed) {
            LOG.warn("A round of live delivery failed and is tried again", failed);
        }
    }
}
