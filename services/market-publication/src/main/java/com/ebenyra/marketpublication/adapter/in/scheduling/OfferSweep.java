package com.ebenyra.marketpublication.adapter.in.scheduling;

import com.ebenyra.marketpublication.application.OfferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Availability is computed on read; this only records that an offer stopped counting, for its consumers. */
@Component
public class OfferSweep {

    private static final Logger LOG = LoggerFactory.getLogger(OfferSweep.class);

    private final OfferService offers;

    public OfferSweep(OfferService offers) {
        this.offers = offers;
    }

    @Scheduled(fixedDelayString = "${ebenyra.publication.sweep-delay:5s}")
    public void sweep() {
        try {
            offers.recordLapsed(100);
        } catch (RuntimeException failed) {
            LOG.warn("Recording lapsed offers failed and is tried again", failed);
        }
    }
}
