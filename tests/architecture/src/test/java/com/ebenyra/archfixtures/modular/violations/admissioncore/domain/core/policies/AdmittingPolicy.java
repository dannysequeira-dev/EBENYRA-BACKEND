package com.ebenyra.archfixtures.modular.violations.admissioncore.domain.core.policies;

import com.ebenyra.common.application.ports.AdmissionMode;

public final class AdmittingPolicy {

    public String mode() {
        return AdmissionMode.REGULAR.name();
    }
}
