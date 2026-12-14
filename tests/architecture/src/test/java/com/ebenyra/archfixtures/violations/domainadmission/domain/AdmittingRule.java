package com.ebenyra.archfixtures.violations.domainadmission.domain;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;

public final class AdmittingRule {

    public void decide(AdmissionGate gate) {
        gate.admit(AdmissionMode.REGULAR);
    }
}
