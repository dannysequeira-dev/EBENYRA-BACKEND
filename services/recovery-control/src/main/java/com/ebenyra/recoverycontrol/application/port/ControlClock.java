package com.ebenyra.recoverycontrol.application.port;

import java.time.Instant;

/** The clock of the control plane, which alone judges its deadlines and expiries. */
public interface ControlClock {

    Instant now();
}
