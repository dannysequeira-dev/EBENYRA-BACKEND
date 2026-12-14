package com.ebenyra.transactions.domain.service.ports.output;

import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.StepCommand;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;

/** Performs a step on the service that owns its effect. Never called inside a transaction. */
public interface SagaSteps {

    StepResult execute(MoneyOperation operation, StepCommand command);

    /**
     * Sends a step that was already recorded once more, as a reassertion after a restore. The owner
     * admits it only while it is itself reasserting, and never records a denial of it.
     */
    StepResult reassert(MoneyOperation operation, StepCommand command);
}
