package com.ebenyra.infrastructure.recoveryadmission;

/** The validated sender epoch, scoped to the synchronous owner request, including its transaction. */
final class SenderEpoch {

    private static final ScopedValue<Long> EPOCH = ScopedValue.newInstance();

    private SenderEpoch() {}

    static ScopedValue.Carrier bind(long epoch) {
        return ScopedValue.where(EPOCH, epoch);
    }

    static boolean matches(long admittedEpoch) {
        return EPOCH.orElse(admittedEpoch) == admittedEpoch;
    }
}
