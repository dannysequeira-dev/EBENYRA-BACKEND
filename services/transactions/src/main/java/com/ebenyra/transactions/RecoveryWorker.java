package com.ebenyra.transactions;

import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Resumes operations whose lease expired, whether after an unknown outcome or a crash. */
@Component
@ConditionalOnBooleanProperty("ebenyra.recovery.enabled")
public class RecoveryWorker {

    private static final Logger LOG = LoggerFactory.getLogger(RecoveryWorker.class);

    private final OperationStore store;
    private final SagaEngine engine;
    private final RecoveryProperties recovery;

    public RecoveryWorker(OperationStore store, SagaEngine engine, RecoveryProperties recovery) {
        this.store = store;
        this.engine = engine;
        this.recovery = recovery;
    }

    @Scheduled(fixedDelayString = "${ebenyra.recovery.interval}")
    public void run() {
        for (int i = 0; i < recovery.batchSize(); i++) {
            Optional<Operation> claimed = store.claim(recovery.lease());
            if (claimed.isEmpty()) {
                return;
            }
            LOG.info(
                    "Recovering operation {} at step {}",
                    claimed.get().id(),
                    claimed.get().step());
            engine.drive(claimed.get());
        }
    }
}
