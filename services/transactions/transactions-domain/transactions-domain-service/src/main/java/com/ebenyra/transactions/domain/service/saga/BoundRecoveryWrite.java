package com.ebenyra.transactions.domain.service.saga;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;
import java.util.function.Supplier;

/** Opens a recovery write only if its original incident and epoch match the admitted context. */
public final class BoundRecoveryWrite {

    private BoundRecoveryWrite() {}

    public static <T> T admitted(
            UnitOfWork transaction, AdmissionMode mode, UUID incidentId, long epoch, Supplier<T> work) {
        return transaction.admittedWith(mode, context -> {
            if (!incidentId.toString().equals(context.incident())) {
                throw Problem.conflict(
                        "INCIDENT_MISMATCH", "The incident is not the one of the current recovery epoch");
            }
            if (context.epoch() != epoch) {
                throw new Problem(
                        ErrorKind.UNAVAILABLE,
                        "RECOVERY_EPOCH_MISMATCH",
                        "The recovery epoch changed before admission",
                        true);
            }
            return work.get();
        });
    }
}
