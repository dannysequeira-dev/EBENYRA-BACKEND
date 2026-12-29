package com.ebenyra.tradingoperations.adapter.in.scheduling;

import com.ebenyra.tradingoperations.application.FollowService;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class FollowWorker {

    private static final Logger LOG = LoggerFactory.getLogger(FollowWorker.class);

    private final FollowService following;

    private final MeterRegistry meters;

    public FollowWorker(FollowService following, MeterRegistry meters) {
        this.meters = meters;
        this.following = following;
        // From the start at zero: an alert on an increase would miss the first one of a counter made with it.
        for (String code : List.of("LINE_OUT_OF_BOUNDS", "LOCKED", "MARKET_CHANGED", "LINE_UNAVAILABLE")) {
            meters.counter("ebenyra.trading.follow.skips", "code", code);
        }
    }

    @Scheduled(fixedDelayString = "${ebenyra.following.poll-delay:2s}")
    public void follow() {
        try {
            following
                    .follow()
                    .forEach(code -> meters.counter("ebenyra.trading.follow.skips", "code", code)
                            .increment());
        } catch (RuntimeException failed) {
            LOG.warn("Following failed and is tried again", failed);
        }
    }
}
