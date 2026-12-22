package com.ebenyra.archfixtures.modular.violations.admissionservice.domain.service.handlers;

import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;

public final class FenceReadingHandler {

    public Object fence(FenceMonitor monitor) {
        return monitor;
    }
}
