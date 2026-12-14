package com.ebenyra.archfixtures.modular.violations.scheduling.domain.service.saga.schedule;

import com.ebenyra.common.recoverytrust.FenceTimeouts;

public final class UnfinishedOperationSchedule {

    public Object timeouts(FenceTimeouts timeouts) {
        return timeouts;
    }
}
