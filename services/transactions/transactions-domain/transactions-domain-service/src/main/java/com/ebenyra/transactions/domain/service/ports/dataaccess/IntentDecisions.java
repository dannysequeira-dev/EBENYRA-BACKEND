package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.IntentDenial;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import java.util.Optional;

/**
 * The one verdict of each idempotency key of a guarded intent. An acceptance commits together with
 * its operation; a final denial commits alone. The unique key makes them mutually exclusive.
 *
 * <p>A recorded acceptance is never used to skip a protection check: it only exists together with
 * the operation it accepted.
 */
public interface IntentDecisions {

    Optional<IntentDenial> findDenial(Scope scope, String caller, OperationType type, String key);

    /** Must run in the transaction that inserts the operation. False when the key is decided. */
    boolean accept(MoneyOperation operation);

    /** False when the key was already decided, by an acceptance or an earlier denial. */
    boolean deny(Scope scope, String caller, OperationType type, String key, String hash, Problem denial);
}
