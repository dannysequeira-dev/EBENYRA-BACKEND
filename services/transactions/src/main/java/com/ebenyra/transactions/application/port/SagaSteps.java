package com.ebenyra.transactions.application.port;

import com.ebenyra.transactions.domain.MoneyOperation;
import com.ebenyra.transactions.domain.StepCommand;
import com.ebenyra.transactions.domain.StepResult;

/** Performs a step on the service that owns its effect. Never called inside a transaction. */
public interface SagaSteps {

    StepResult execute(MoneyOperation operation, StepCommand command);

    /**
     * Sends a step that was already recorded once more, as a reassertion after a restore. The owner
     * admits it only while it is itself reasserting, and never records a denial of it.
     */
    StepResult reassert(MoneyOperation operation, StepCommand command);
}
