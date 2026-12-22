package com.ebenyra.archfixtures.modular.violations.admissioncontext.domain.core.policies;

import com.ebenyra.common.application.ports.AdmittedContext;

public final class ContextDecidingPolicy {

    public long epoch(AdmittedContext context) {
        return context.epoch();
    }
}
