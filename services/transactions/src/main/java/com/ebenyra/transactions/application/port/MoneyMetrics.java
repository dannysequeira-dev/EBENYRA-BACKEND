package com.ebenyra.transactions.application.port;

import com.ebenyra.transactions.domain.OperationStatus;
import com.ebenyra.transactions.domain.OperationType;
import com.ebenyra.transactions.domain.Product;

/** The outcomes that operations staff watch. */
public interface MoneyMetrics {

    void operationFinished(OperationType type, OperationStatus outcome);

    void sagaAttemptFailed(OperationType type);

    void reservationExpired(Product product);

    void reservationExpiryFailed(Product product);
}
