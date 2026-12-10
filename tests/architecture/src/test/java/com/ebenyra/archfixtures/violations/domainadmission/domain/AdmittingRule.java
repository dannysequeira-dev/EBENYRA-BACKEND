package com.ebenyra.archfixtures.violations.domainadmission.domain;

import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.AdmissionMode;

public final class AdmittingRule {

    public void decide(AdmissionGate gate) {
        gate.admit(AdmissionMode.REGULAR);
    }
}
