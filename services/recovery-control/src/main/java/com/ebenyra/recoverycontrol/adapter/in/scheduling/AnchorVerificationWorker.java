package com.ebenyra.recoverycontrol.adapter.in.scheduling;

import com.ebenyra.recoverycontrol.application.AnchorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Verifies the anchor at startup and on a schedule, so that a restore of this control plane is seen without waiting for
 * a lease request. It does nothing else: a detection is sticky and refuses leases through the use case.
 */
@Component
@ConditionalOnBooleanProperty("ebenyra.recovery-control.anchor.enabled")
public class AnchorVerificationWorker {

    private final AnchorService service;

    public AnchorVerificationWorker(AnchorService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${ebenyra.recovery-control.anchor.verify-every}")
    public void run() {
        service.verify();
    }
}
