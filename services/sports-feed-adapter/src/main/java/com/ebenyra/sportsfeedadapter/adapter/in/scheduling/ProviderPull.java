package com.ebenyra.sportsfeedadapter.adapter.in.scheduling;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.application.PullService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Triggers the pull of the one configured stream. */
public class ProviderPull {

    private static final Logger LOG = LoggerFactory.getLogger(ProviderPull.class);

    private final PullService pulls;
    private final Scope scope;
    private final String providerId;
    private final String streamId;

    public ProviderPull(PullService pulls, Scope scope, String providerId, String streamId) {
        this.pulls = pulls;
        this.scope = scope;
        this.providerId = providerId;
        this.streamId = streamId;
    }

    @Scheduled(fixedDelayString = "${ebenyra.feed.pull.delay:5s}")
    public void pull() {
        try {
            int dropped = pulls.pull(scope, providerId, streamId).dropped();
            if (dropped > 0) {
                LOG.warn("{} feed messages of another identity dropped for provider {}", dropped, providerId);
            }
        } catch (Problem refused) {
            LOG.warn("Feed pull of provider {} stopped: {}", providerId, refused.code());
        }
    }
}
