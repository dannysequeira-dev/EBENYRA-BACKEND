package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.AcceptedRoots;

/** The trust roots, which come from deployment configuration and never from the control database. */
public interface TrustAnchors {

    AcceptedRoots accepted();
}
