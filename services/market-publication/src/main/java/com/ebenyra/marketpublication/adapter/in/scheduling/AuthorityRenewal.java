package com.ebenyra.marketpublication.adapter.in.scheduling;

import com.ebenyra.marketpublication.application.AuthorityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** An event whose owner does not answer is not renewed and stops being offered by itself. */
@Component
public class AuthorityRenewal {

    private static final Logger LOG = LoggerFactory.getLogger(AuthorityRenewal.class);

    private final AuthorityService authority;

    public AuthorityRenewal(AuthorityService authority) {
        this.authority = authority;
    }

    @Scheduled(fixedDelayString = "${ebenyra.publication.sweep-delay:5s}")
    public void renew() {
        try {
            authority.renew(100);
        } catch (RuntimeException failed) {
            LOG.warn("Renewing the authority of a board failed; it lapses unless a later attempt succeeds", failed);
        }
    }
}
