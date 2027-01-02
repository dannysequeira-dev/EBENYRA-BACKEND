package com.ebenyra.playeraccount.adapter.in.scheduling;

import com.ebenyra.playeraccount.application.WitnessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Reads the security chain of S02 every ten seconds, when S02 is configured. */
public class IdentityWitnessJob {

    private static final Logger LOG = LoggerFactory.getLogger(IdentityWitnessJob.class);

    private final WitnessService witness;

    public IdentityWitnessJob(WitnessService witness) {
        this.witness = witness;
    }

    @Scheduled(
            initialDelayString = "${ebenyra.players.identity-poll-delay:10s}",
            fixedDelayString = "${ebenyra.players.identity-poll-delay:10s}")
    public void poll() {
        try {
            witness.poll();
        } catch (RuntimeException unavailable) {
            // No answer is no evidence: nothing is flagged.
            LOG.debug("The identity service could not be witnessed", unavailable);
        }
    }
}
