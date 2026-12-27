package com.ebenyra.tradingoperations.adapter.in.scheduling;

import com.ebenyra.tradingoperations.application.FollowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class FollowWorker {

    private static final Logger LOG = LoggerFactory.getLogger(FollowWorker.class);

    private final FollowService following;

    public FollowWorker(FollowService following) {
        this.following = following;
    }

    @Scheduled(fixedDelayString = "${ebenyra.following.poll-delay:2s}")
    public void follow() {
        try {
            following.follow();
        } catch (RuntimeException failed) {
            LOG.warn("Following failed and is tried again", failed);
        }
    }
}
