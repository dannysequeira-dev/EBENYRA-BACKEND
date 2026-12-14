package com.ebenyra.transactions.domain.service.ports.output;

import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;

/** The outcomes that operations staff watch. */
public interface MoneyMetrics {

    void operationFinished(OperationType type, OperationStatus outcome);

    void sagaAttemptFailed(OperationType type);

    void reservationExpired(Product product);

    void reservationExpiryFailed(Product product);
}
