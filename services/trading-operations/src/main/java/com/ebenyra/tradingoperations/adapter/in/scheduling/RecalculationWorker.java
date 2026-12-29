package com.ebenyra.tradingoperations.adapter.in.scheduling;

import com.ebenyra.tradingoperations.application.FamilyRecalculationService;
import com.ebenyra.tradingoperations.domain.Instruction;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RecalculationWorker {

    private static final Logger LOG = LoggerFactory.getLogger(RecalculationWorker.class);

    private final FamilyRecalculationService recalculation;

    private final MeterRegistry meters;

    public RecalculationWorker(FamilyRecalculationService recalculation, MeterRegistry meters) {
        this.meters = meters;
        this.recalculation = recalculation;
        // From the start at zero: an alert on an increase would miss the first one of a counter made with it.
        for (Instruction.State state : Instruction.State.values()) {
            meters.counter("ebenyra.trading.recalculations", "state", state.name());
        }
    }

    @Scheduled(fixedDelayString = "${ebenyra.following.poll-delay:2s}")
    public void recalculate() {
        try {
            recalculation
                    .recalculate()
                    .forEach(state -> meters.counter("ebenyra.trading.recalculations", "state", state.name())
                            .increment());
        } catch (RuntimeException failed) {
            LOG.warn("Recalculation failed and is tried again", failed);
        }
    }
}
