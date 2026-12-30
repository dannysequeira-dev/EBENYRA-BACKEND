package com.ebenyra.tenancypolicy.adapter.in.scheduling;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.DomainService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Repeats the proof of verified and failing hosts. */
@Component
public class DomainRecheckJob {

    private static final Logger LOG = LoggerFactory.getLogger(DomainRecheckJob.class);

    private final DomainService domains;

    public DomainRecheckJob(DomainService domains) {
        this.domains = domains;
    }

    @Scheduled(
            initialDelayString = "${ebenyra.tenancy.domain-recheck-delay:60s}",
            fixedDelayString = "${ebenyra.tenancy.domain-recheck-delay:60s}")
    public void recheck() {
        try {
            domains.recheck();
        } catch (Problem closed) {
            LOG.debug("Domain recheck skipped: {}", closed.code());
        }
    }
}
