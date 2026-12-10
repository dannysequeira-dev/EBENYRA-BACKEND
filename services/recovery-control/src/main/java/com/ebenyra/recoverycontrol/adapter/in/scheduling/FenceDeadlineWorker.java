package com.ebenyra.recoverycontrol.adapter.in.scheduling;

import com.ebenyra.recoverycontrol.application.IncidentService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Declares an incident fenced once its quiet period has passed. It takes no other step, and none
 * toward reopening.
 */
@Component
@ConditionalOnBooleanProperty("ebenyra.recovery-control.deadline-worker.enabled")
public class FenceDeadlineWorker {

    private final IncidentService service;

    public FenceDeadlineWorker(IncidentService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${ebenyra.recovery-control.deadline-worker.interval}")
    public void run() {
        service.completeFencing();
    }
}
