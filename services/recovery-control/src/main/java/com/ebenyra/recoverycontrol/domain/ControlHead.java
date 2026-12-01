package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.Problem;

/** The head of the control plane: which environment and deployment its database serves. */
public record ControlHead(String environment, String deployment) {

    /** A database of another environment or deployment is never written to. */
    public void requireServes(ControlHead expected) {
        if (!equals(expected)) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "CONTROL_PLANE_MISCONFIGURED",
                    "The control database serves another environment or deployment",
                    false);
        }
    }
}
