package com.ebenyra.transactions.domain.service.ports.output;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.events.OperationEvent;
import java.util.UUID;

/** Records a saga fact in the transaction of the state change it describes. */
public interface OperationEvents {

    void publish(Scope scope, UUID operationId, OperationEvent event);
}
