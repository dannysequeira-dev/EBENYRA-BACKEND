package com.ebenyra.transactions.domain.service.ports.output;

import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.StepCommand;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import java.util.UUID;

/** Performs a step on the service that owns its effect. Never called inside a transaction. */
public interface SagaSteps {

    StepResult execute(MoneyOperation operation, StepCommand command);

    /**
     * Sends a step that was already recorded once more, as a reassertion after a restore. The owner
     * admits it only while it is itself reasserting, and never records a denial of it. The send must
     * use the incident and epoch of the run that requested it, never adopt a later recovery lease.
     */
    StepResult reassert(MoneyOperation operation, StepCommand command, UUID incidentId, long epoch);
}
